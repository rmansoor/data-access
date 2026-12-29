#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 CrossWalk Data
# SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary
"""Fails when a jar the build took from the helix-10.1 dependency registry differs from its pinned sha256, or is missing.

usage: check-registry-pins.py <registry-pins.txt>   (run after the build; reads the local Maven repository,
       $MAVEN_REPO or ~/.m2/repository). A pin may name a classifier: group:artifact:version:tests.
"""
import hashlib
import os
import sys

repo = os.environ.get('MAVEN_REPO') or os.path.expanduser('~/.m2/repository')
bad = []
n = 0
for line in open(sys.argv[1]):
    line = line.split('#', 1)[0].strip()
    if not line:
        continue
    gav, sha = line.split()
    parts = gav.split(':')
    group, artifact, version = parts[:3]
    classifier = '-' + parts[3] if len(parts) > 3 else ''
    path = os.path.join(repo, group.replace('.', '/'), artifact, version, '%s-%s%s.jar' % (artifact, version, classifier))
    n += 1
    if not os.path.isfile(path):
        bad.append('MISSING  %s: the build did not resolve it (remove the pin if it is no longer used)' % gav)
        continue
    actual = hashlib.sha256(open(path, 'rb').read()).hexdigest()
    if actual != sha:
        bad.append('CHANGED  %s: sha256 %s, pinned %s' % (gav, actual, sha))
print('%d pinned registry jars checked, %d problem(s)' % (n, len(bad)))
for b in bad:
    print(b)
sys.exit(1 if bad else 0)
