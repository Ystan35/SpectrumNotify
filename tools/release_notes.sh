#!/usr/bin/env bash
# Prints one version's CHANGELOG.md entry, without its "## ..." heading: the summary line and the "- " items.
# The GitHub release page shows it (build.yml), and the release guard checks it has a summary and items.
#
#   tools/release_notes.sh 0.39.0
set -euo pipefail
cd "$(dirname "$0")/.."

[ -n "${1:-}" ] || { echo "usage: $0 <versionName>" >&2; exit 2; }
awk -v v="$1" '
  /^## / { if (on) exit; on = (index($0, "## " v " (") == 1); next }
  on { lines[++n] = $0 }
  END {
    while (n > 0 && lines[n] ~ /^[[:space:]]*$/) n--
    s = 1
    while (s <= n && lines[s] ~ /^[[:space:]]*$/) s++
    for (i = s; i <= n; i++) print lines[i]
  }' CHANGELOG.md
