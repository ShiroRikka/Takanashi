#!/usr/bin/env bash
#
# Single entry point for the official release workflow to obtain the version
# being released, so both trigger paths produce the same step outputs.
#
# Usage:
#   scripts/ci/resolve-release-version.sh --bump patch|minor|major \
#     [--gradle-file FILE]      # workflow_dispatch: compute the next version
#   scripts/ci/resolve-release-version.sh --read [--gradle-file FILE]
#                               # tag push: trust the version already committed
#
# Emits `version_name`, `version_code`, `tag` and `mode` (bump|read); when
# GITHUB_OUTPUT is set the same lines are appended there.

set -euo pipefail

script_dir=$(cd -- "$(dirname -- "$0")" && pwd)

mode=""
bump=""
gradle_file="app/build.gradle.kts"

while [ $# -gt 0 ]; do
  case "$1" in
    --bump) mode="bump"; bump="${2:-}"; shift 2 ;;
    --read) mode="read"; shift ;;
    --gradle-file) gradle_file="${2:-}"; shift 2 ;;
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

# Both helpers are called with GITHUB_OUTPUT unset so that only this script
# writes step outputs; the workflow reads one uniform set of keys.
case "$mode" in
  bump)
    output=$(GITHUB_OUTPUT= bash "$script_dir/bump-app-version.sh" --bump "$bump" --gradle-file "$gradle_file")
    ;;
  read)
    output=$(GITHUB_OUTPUT= bash "$script_dir/read-app-version.sh" "$gradle_file")
    ;;
  "") fail "Either --bump LEVEL or --read is required." ;;
esac

version_name=$(printf '%s\n' "$output" | sed -n 's/^version_name=//p')
version_code=$(printf '%s\n' "$output" | sed -n 's/^version_code=//p')

[ -n "$version_name" ] || fail "Could not resolve versionName from $gradle_file."
[ -n "$version_code" ] || fail "Could not resolve versionCode from $gradle_file."

tag="v${version_name}"

echo "version_name=$version_name"
echo "version_code=$version_code"
echo "tag=$tag"
echo "mode=$mode"

if [ -n "${GITHUB_OUTPUT:-}" ]; then
  {
    echo "version_name=$version_name"
    echo "version_code=$version_code"
    echo "tag=$tag"
    echo "mode=$mode"
  } >> "$GITHUB_OUTPUT"
fi
