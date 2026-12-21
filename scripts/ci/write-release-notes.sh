#!/usr/bin/env bash
#
# Write the Markdown body of an official release: version header, the list of
# user-facing changes since the previous official release, and one line of
# build provenance.
#
# Usage:
#   scripts/ci/write-release-notes.sh --output FILE --version-name X.Y.Z \
#     --version-code N [--previous-tag TAG] [--commit SHA] [--run-url URL]
#
# The body is rendered inside the in-app update dialog, so it stays short and
# skips merge commits, the workflow's own version-bump commits and the noisy
# "Merge ticket/..." subjects.

set -euo pipefail

output=""
version_name=""
version_code=""
previous_tag=""
commit=""
run_url=""
limit=50

while [ $# -gt 0 ]; do
  case "$1" in
    --output) output="${2:-}"; shift 2 ;;
    --version-name) version_name="${2:-}"; shift 2 ;;
    --version-code) version_code="${2:-}"; shift 2 ;;
    --previous-tag) previous_tag="${2:-}"; shift 2 ;;
    --commit) commit="${2:-}"; shift 2 ;;
    --run-url) run_url="${2:-}"; shift 2 ;;
    --limit) limit="${2:-}"; shift 2 ;;
    *)
      echo "::error::Unknown argument: $1" >&2
      exit 2
      ;;
  esac
done

fail() {
  echo "::error::$1" >&2
  exit 1
}

[ -n "$output" ] || fail "--output is required"
[ -n "$version_name" ] || fail "--version-name is required"
[ -n "$version_code" ] || fail "--version-code is required"

if [ -n "$previous_tag" ]; then
  revision_range="${previous_tag}..HEAD"
  range_note="自 ${previous_tag} 以来的变更"
else
  revision_range="HEAD"
  range_note="首个正式版本"
fi

subjects=""
if git rev-parse --git-dir >/dev/null 2>&1; then
  subjects=$(git log --no-merges --pretty=format:'- %s' "$revision_range" -- . 2>/dev/null \
    | grep -v -- '- chore(release): ' \
    | head -n "$limit" || true)
fi

{
  echo "Takanashi v${version_name}（versionCode ${version_code}）"
  echo
  echo "#### ${range_note}"
  echo
  if [ -n "$subjects" ]; then
    printf '%s\n' "$subjects"
  else
    echo "- 本版本仅包含版本号变更。"
  fi
  echo
  if [ -n "$commit" ] || [ -n "$run_url" ]; then
    provenance=""
    if [ -n "$commit" ]; then
      provenance="提交 \`${commit}\`"
    fi
    if [ -n "$run_url" ]; then
      if [ -n "$provenance" ]; then
        provenance="${provenance} · "
      fi
      provenance="${provenance}[构建日志](${run_url})"
    fi
    echo "${provenance}"
  fi
} > "$output"

echo "Wrote release notes to $output"
