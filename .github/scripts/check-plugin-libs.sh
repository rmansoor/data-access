#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 CrossWalk Data
# SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary
# CWBA-969: studio-common (the shared AI provider, the transformation policy) ships only in data-access's own plugin lib,
# never where the server or another plugin would load it, and the HTTP client the AI providers use comes in one version.
# Usage: check-plugin-libs.sh <data-access-plugin zip>
set -euo pipefail
zip="${1:?the data-access plugin zip}"
entries=$(unzip -Z1 "$zip")
fail=0

common=$(grep -E '(^|/)studio-common[^/]*\.jar$' <<<"$entries" || true)
if [ "$(grep -c . <<<"$common")" -ne 1 ] || ! grep -qE '^data-access/lib/studio-common-[^/]+\.jar$' <<<"$common"; then
  echo "::error title=studio-common outside data-access/lib::studio-common must be in data-access/lib exactly once, found: ${common:-none}"
  fail=1
fi
if grep -qiE '(^|/)WEB-INF/' <<<"$entries"; then
  echo "::error title=Server files in the plugin::the plugin zip holds WEB-INF entries; nothing of it may go to the server's lib"
  fail=1
fi
for lib in okhttp okio-jvm kotlin-stdlib anthropic-java-core; do
  n=$(grep -cE "^data-access/lib/${lib}-[0-9][^/]*\.jar$" <<<"$entries" || true)
  if [ "$n" -gt 1 ]; then
    echo "::error title=Two versions of ${lib}::$(grep -E "^data-access/lib/${lib}-[0-9]" <<<"$entries" | tr '\n' ' ')"
    fail=1
  fi
done
[ "$fail" -eq 0 ] && echo "studio-common only in data-access/lib; one version each of okhttp, okio, kotlin and the Anthropic SDK"
exit "$fail"
