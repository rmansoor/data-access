#!/usr/bin/env python3
# Copyright (c) 2026 CrossWalk Data. All rights reserved.
"""Provenance check for a helix-10.1 branch: no code from upstream after its licence switch.

helix-10.1 is upstream 10.1 (open licence) plus our own changes. Upstream later moved to the Business
Source License. This check fails when the branch contains anything that only exists in upstream's
history after that switch.

Usage:
  scan.py --branch REF --t10 REF --pre REF --bsl SHA[,SHA...] --upstream-refs PATTERN[,PATTERN...]
          [--rebrand REF --post REF] [--json OUT]

  --branch         the branch to check (for example HEAD)
  --t10            upstream's 10.1 branch (open licence)
  --pre            upstream's last commit before the licence switch
  --bsl            the commits that switched upstream to the Business Source License
  --upstream-refs  ref patterns for upstream's branches (for example refs/remotes/upstream/*)
  --rebrand        our other branch, which was built on upstream code after the switch (optional)
  --post           an upstream commit after the switch that --rebrand was imported from (with --rebrand)

Fails (exit 1) on:
  post-bsl-blob      a file whose content (blob) exists only in upstream commits after the switch,
                     at the same path
  post-bsl-patch     a commit on the branch whose patch-id equals an upstream commit after the switch,
                     unless it is a `cherry-pick -x` of an open upstream commit
  bsl-text           the text "Business Source License" in any file
  copied-whole       a file that exists in 10.1, was changed upstream after the switch, and is identical to
                     its --rebrand version, which differs from 10.1: such a file was copied whole from
                     --rebrand and carries upstream's post-switch changes under ours
Warns on:
  content-only       a blob found only after the switch, but under another path (empty or boilerplate files)
"""
import argparse
import json
import subprocess
import sys

# The scan's own files contain the licence name they search for. Exactly these paths are skipped by the
# bsl-text check; any other file, in .github or elsewhere, is still checked.
BSL_TEXT_SELF = frozenset({
    '.github/provenance/scan.py',
    '.github/provenance/test_scan.py',
    '.github/workflows/provenance.yml',
})

def git(*args, text=True, stdin=None):
    r = subprocess.run(['git', *args], capture_output=True, text=text, input=stdin)
    if r.returncode != 0:
        raise SystemExit(f"git {' '.join(args[:3])} failed: {r.stderr if text else r.stderr.decode()}")
    return r.stdout


def refs_matching(patterns):
    out = []
    for p in patterns:
        out += [l for l in git('for-each-ref', '--format=%(refname)', p).split() if not l.endswith('/HEAD')]
    if not out:
        raise SystemExit(f'no refs match {patterns}')
    return out


def tree(ref):
    d = {}
    for line in git('ls-tree', '-r', '-z', ref).split('\0'):
        if line:
            meta, path = line.split('\t', 1)
            d[path] = meta.split()[2]
    return d


def build_index(upstream, bsl, pre, t10):
    """tainted: upstream commits after a licence-switch commit; openset: commits of 10.1 and pre-switch history;
    idx: blob -> [(commit, path)] over all upstream commits."""
    tainted = set()
    for c in bsl:
        for r in upstream:
            tainted |= set(git('rev-list', '--ancestry-path', f'{c}^..{r}').split())
    openset = set(git('rev-list', pre, t10).split())
    idx = {}
    commit = None
    for line in git('log', '--raw', '-m', '--no-abbrev', '--no-renames', '--root', '--format=C%H', *upstream).splitlines():
        if line.startswith('C'):
            commit = line[1:]
        elif line.startswith(':'):
            meta, path = line.split('\t', 1)
            blob = meta.split()[3]
            if blob != '0' * 40:
                idx.setdefault(blob, []).append((commit, path))
    return tainted, openset, idx


def patch_ids(revs):
    out = {}
    for i in range(0, len(revs), 200):
        show = git('show', '--no-color', '--format=commit %H', *revs[i:i + 200], text=False)
        pid = subprocess.run(['git', 'patch-id', '--stable'], input=show, capture_output=True).stdout.decode()
        for line in pid.splitlines():
            p, c = line.split()
            out[c] = p
    return out


def scan(a):
    upstream = refs_matching(a.upstream_refs.split(','))
    bsl = a.bsl.split(',')
    for c in bsl:
        for base in (a.t10, a.pre):
            if subprocess.run(['git', 'merge-base', '--is-ancestor', c, base]).returncode == 0:
                raise SystemExit(f'{c} (a licence-switch commit) is in {base}: --t10 and --pre must be open history')
    tainted, openset, idx = build_index(upstream, bsl, a.pre, a.t10)
    branch = tree(a.branch)
    res = {'branch': a.branch, 'files': len(branch), 'post-bsl-blob': [], 'post-bsl-patch': [], 'bsl-text': [],
           'copied-whole': [], 'content-only': []}

    for path, blob in branch.items():
        hits = idx.get(blob)
        if not hits or any(c in openset or c not in tainted for c, _ in hits):
            continue
        if any(p == path for _, p in hits):
            res['post-bsl-blob'].append(path)
        else:
            res['content-only'].append(path)

    res['bsl-text'] = [f for f in (l.split(':', 1)[1] for l in
                       subprocess.run(['git', 'grep', '-l', '-I', 'Business Source License', a.branch],
                                      capture_output=True, text=True).stdout.splitlines())
                       if f not in BSL_TEXT_SELF]

    branch_only = [c for c in git('rev-list', '--no-merges', a.branch).split() if c not in openset]
    post_only = [c for c in tainted if c not in openset]
    bp = patch_ids(branch_only)
    pp = {v: k for k, v in patch_ids(post_only).items()}
    for c, p in bp.items():
        if p not in pp:
            continue
        msg = git('log', '-1', '--format=%B', c)
        picked = [git('rev-parse', s).strip() for s in
                  [w.split()[-1].rstrip(')') for w in msg.splitlines() if 'cherry picked from commit' in w]]
        if not any(s in openset for s in picked):
            res['post-bsl-patch'].append({'commit': c[:10], 'equals': pp[p][:10]})

    if a.rebrand:
        t10, post, ours = tree(a.t10), tree(a.post), tree(a.rebrand)
        for path, blob in branch.items():
            if path in t10 and path in post and path in ours and blob == ours[path] \
                    and t10[path] != post[path] and ours[path] != t10[path]:
                res['copied-whole'].append(path)
    return res


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    for name in ('branch', 't10', 'pre', 'bsl', 'upstream-refs'):
        ap.add_argument('--' + name, required=True)
    ap.add_argument('--rebrand')
    ap.add_argument('--post')
    ap.add_argument('--json')
    a = ap.parse_args(argv)
    if bool(a.rebrand) != bool(a.post):
        ap.error('--rebrand and --post go together')
    res = scan(a)
    if a.json:
        with open(a.json, 'w') as f:
            json.dump(res, f, indent=1)
    failing = ('post-bsl-blob', 'post-bsl-patch', 'bsl-text', 'copied-whole')
    print(json.dumps({k: (len(v) if isinstance(v, list) else v) for k, v in res.items()}))
    for k in failing + ('content-only',):
        for item in res[k][:50]:
            print(f"{'FAIL' if k in failing else 'WARN'} {k}: {item}")
    return 1 if any(res[k] for k in failing) else 0


if __name__ == '__main__':
    sys.exit(main())
