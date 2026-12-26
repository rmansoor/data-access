#!/usr/bin/env python3
# Copyright (c) 2026 CrossWalk Data. All rights reserved.
"""Tests for scan.py on a small repository made up for the purpose.

History:
  base      10.1 version of Helper.java and HelperTest.java (open licence); the 10.1 branch and the last
            commit before the switch
  switch    upstream changes the licence header to the Business Source License (the switch commit)
  later     upstream changes HelperTest.java after the switch
  rebrand   our branch, imported from `later`, adds our own line to HelperTest.java
  helix     our 10.1 branch, from base

Run: python3 .github/provenance/test_scan.py
"""
import os
import subprocess
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import scan  # noqa: E402

OPEN = '/* Licensed under the GNU Lesser General Public License 2.1 */\n'
BSL = '/* Use of this software is governed by the Business Source License */\n'


def run(*args, cwd):
    subprocess.run(args, cwd=cwd, check=True, capture_output=True)


def write(root, path, text):
    full = os.path.join(root, path)
    os.makedirs(os.path.dirname(full), exist_ok=True)
    with open(full, 'w') as f:
        f.write(text)


def commit(root, msg):
    run('git', 'add', '-A', cwd=root)
    run('git', '-c', 'user.name=t', '-c', 'user.email=t@t', 'commit', '-q', '-m', msg, cwd=root)
    return subprocess.run(['git', 'rev-parse', 'HEAD'], cwd=root, capture_output=True, text=True).stdout.strip()


class ScanTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        r = self.root = self.tmp.name
        run('git', 'init', '-q', '-b', 'main', cwd=r)
        self.helper_10 = OPEN + 'class Helper { int a() { return 1; } }\n'
        self.test_10 = OPEN + 'class HelperTest { void t1() {} }\n'
        write(r, 'src/Helper.java', self.helper_10)
        write(r, 'src/HelperTest.java', self.test_10)
        self.base = commit(r, 'base')
        run('git', 'branch', 'up/10.1', cwd=r)
        run('git', 'branch', 'helix', cwd=r)
        write(r, 'src/Helper.java', BSL + 'class Helper { int a() { return 1; } }\n')
        write(r, 'src/HelperTest.java', BSL + 'class HelperTest { void t1() {} }\n')
        self.switch = commit(r, 'switch licence')
        self.test_post = BSL + 'class HelperTest { void t1() {} void upstreamLater() {} }\n'
        write(r, 'src/HelperTest.java', self.test_post)
        self.later = commit(r, 'upstream change after the switch')
        run('git', 'branch', 'up/master', cwd=r)
        run('git', 'checkout', '-q', '-b', 'rebrand', cwd=r)
        self.test_ours = self.test_post.replace('void t1() {}', 'void t1() {} void ours() {}')
        write(r, 'src/HelperTest.java', self.test_ours)
        commit(r, 'our change')
        run('git', 'checkout', '-q', 'helix', cwd=r)
        self.cwd = os.getcwd()
        os.chdir(r)

    def tearDown(self):
        os.chdir(self.cwd)
        self.tmp.cleanup()

    def scan(self, **extra):
        args = ['--branch', 'HEAD', '--t10', 'up/10.1', '--pre', self.base, '--bsl', self.switch,
                '--upstream-refs', 'refs/heads/up/*']
        for k, v in extra.items():
            args += ['--' + k, v]
        return scan.main(args)

    def test_clean_branch_passes(self):
        write(self.root, 'src/HelperTest.java', self.test_10.replace('void t1() {}', 'void t1() {} void ours() {}'))
        commit(self.root, 'our change on 10.1')
        self.assertEqual(0, self.scan(rebrand='rebrand', post=self.later))

    def test_file_copied_whole_from_rebrand_fails(self):
        # the case the copied-whole check exists for: a 10.1 test file taken whole from our other branch carries
        # upstream's post-switch method under our own change, and its header says BSL
        write(self.root, 'src/HelperTest.java', self.test_ours.replace(BSL, OPEN))
        commit(self.root, 'took the file from rebrand, fixed only the header')
        res = scan.scan(scan_args(self, rebrand='rebrand', post=self.later))
        self.assertEqual([], res['bsl-text'])
        self.assertEqual([], res['copied-whole'], 'header changed, so the blob differs from rebrand')
        # the same file copied byte for byte is caught by copied-whole even though its blob is unique
        write(self.root, 'src/HelperTest.java', self.test_ours)
        commit(self.root, 'took the file from rebrand as it is')
        res = scan.scan(scan_args(self, rebrand='rebrand', post=self.later))
        self.assertEqual(['src/HelperTest.java'], res['copied-whole'])
        self.assertEqual(1, self.scan(rebrand='rebrand', post=self.later))

    def test_post_switch_blob_fails(self):
        write(self.root, 'src/HelperTest.java', self.test_post)
        commit(self.root, 'took upstream post-switch file')
        res = scan.scan(scan_args(self))
        self.assertIn('src/HelperTest.java', res['post-bsl-blob'])
        self.assertEqual(1, self.scan())

    def test_bsl_text_fails(self):
        write(self.root, 'src/New.java', BSL + 'class New {}\n')
        commit(self.root, 'new file with the wrong header')
        res = scan.scan(scan_args(self))
        self.assertEqual(['src/New.java'], res['bsl-text'])

    def test_bsl_text_only_own_files_skipped(self):
        # the scan's own three files are skipped; the same text anywhere else in .github still fails
        for f in sorted(scan.BSL_TEXT_SELF):
            write(self.root, f, BSL)
        write(self.root, '.github/provenance/other.py', BSL)
        write(self.root, '.github/workflows/other.yml', BSL)
        write(self.root, '.github/scan.py', BSL)
        commit(self.root, 'licence text in .github')
        res = scan.scan(scan_args(self))
        self.assertEqual(['.github/provenance/other.py', '.github/scan.py', '.github/workflows/other.yml'],
                         sorted(res['bsl-text']))
        self.assertEqual(1, self.scan())

    def test_post_switch_commit_patch_fails(self):
        # the licence-switch commit itself, cherry-picked without -x: its patch-id equals an upstream commit after
        # the switch
        run('git', '-c', 'user.name=t', '-c', 'user.email=t@t', 'cherry-pick', self.switch, cwd=self.root)
        res = scan.scan(scan_args(self))
        self.assertEqual(1, len(res['post-bsl-patch']))
        self.assertEqual(1, self.scan())

def scan_args(t, **extra):
    import argparse
    return argparse.Namespace(branch='HEAD', t10='up/10.1', pre=t.base, bsl=t.switch, upstream_refs='refs/heads/up/*',
                              rebrand=extra.get('rebrand'), post=extra.get('post'), json=None)

if __name__ == '__main__':
    unittest.main()
