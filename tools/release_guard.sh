#!/usr/bin/env bash
# Release guard: the app must never ship changes under an old version number, or "Check for update" says
# "latest" and phones never get them (CHANGELOG 0.25.x; the 0.38.0 review fixes reached main without a bump).
#
#   tools/release_guard.sh            fail (exit 1) when the rules below are broken
#   tools/release_guard.sh --warn     only print GitHub warnings (for branches and pull requests)
#
# Compared with the last release tag (vX.Y.Z), so run it on a checkout with tags (fetch-depth: 0):
#   1. app code changed since the tag  ->  versionCode must be higher than the tag's
#   2. versionCode higher than the tag's  ->  CHANGELOG.md has "## <versionName> (versionCode <code>)"
#   3. that entry starts with a one-line summary and has "- **Title:** ..." items: the app's What's new card and the
#      GitHub release page show them (tools/release_notes.sh)
set -euo pipefail
cd "$(dirname "$0")/.."

mode=fail
[ "${1:-}" = "--warn" ] && mode=warn

problem() {
  found=1
  if [ "$mode" = warn ]; then echo "::warning title=Release guard::$1"; else echo "::error title=Release guard::$1"; failed=1; fi
}
failed=0
found=0

code_of() { git show "$1:app/build.gradle.kts" | grep -oP 'versionCode = \K[0-9]+'; }
code=$(grep -oP 'versionCode = \K[0-9]+' app/build.gradle.kts)
name=$(grep -oP 'versionName = "\K[^"]+' app/build.gradle.kts)

tag=$(git describe --tags --abbrev=0 --match 'v[0-9]*' HEAD 2>/dev/null || true)
if [ -z "$tag" ]; then
  echo "Release guard: no release tag reachable (shallow checkout?); nothing to compare with."
  exit 0
fi
tag_code=$(code_of "$tag")

# app code only: the tag's "Publish ... latest.json" commit, docs and tools do not count
if git diff --quiet "$tag" HEAD -- app/src app/build.gradle.kts; then app_changed=0; else app_changed=1; fi

echo "Release guard: $name ($code) vs $tag ($tag_code); app code changed: $app_changed"

if [ "$app_changed" = 1 ] && [ "$code" -le "$tag_code" ]; then
  problem "The app changed since $tag but versionCode is still $code. Raise versionCode and versionName in app/build.gradle.kts, or phones will not be offered the update."
fi
if [ "$code" -gt "$tag_code" ] && ! grep -qF "## $name (versionCode $code)" CHANGELOG.md; then
  problem "CHANGELOG.md has no entry \"## $name (versionCode $code)\" for the new version."
fi
if [ "$code" -gt "$tag_code" ] && grep -qF "## $name (versionCode $code)" CHANGELOG.md; then
  notes=$(bash tools/release_notes.sh "$name")
  first=$(printf '%s\n' "$notes" | grep -v '^[[:space:]]*$' | head -n 1 || true)
  case "$first" in
    ""|"- "*|"* "*) problem "CHANGELOG.md's $name entry has no summary line: start it with one sentence on what this version brings (Home's What's new card shows it).";;
  esac
  if ! printf '%s\n' "$notes" | grep -qE '^- \*\*[^*]+\*\*'; then
    problem "CHANGELOG.md's $name entry has no \"- **Title:** text\" item for What's new to show."
  fi
fi
if [ "$code" -lt "$tag_code" ]; then
  problem "versionCode $code is lower than $tag's $tag_code."
fi

[ "$found" = 0 ] && echo "Release guard: OK"
exit "$failed"
