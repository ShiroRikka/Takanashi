#!/usr/bin/env bash
#
# Prepare release assets for the release workflows: verify that the signed
# release APK exists, copy it under its published file name, write
# build-metadata.json (and optionally checksums.txt), then list the assets.
#
# Usage:
#   scripts/ci/prepare-release-assets.sh \
#     --apk-source PATH --apk-name NAME --tag TAG \
#     --version-code N --version-name X.Y.Z \
#     [--checksums] [--print-checksums]
#
# Expects the workflow run context in the environment: GITHUB_RUN_ID,
# GITHUB_RUN_NUMBER, GITHUB_SERVER_URL, GITHUB_REPOSITORY and GITHUB_SHA
# (with defaults suitable for local runs).
#
# The release-assets directory is created in the current working directory.

set -euo pipefail

script_dir=$(cd -- "$(dirname -- "$0")" && pwd)

apk_source=""
apk_name=""
tag=""
version_code=""
version_name=""
checksums=0
print_checksums=0

while [ $# -gt 0 ]; do
  case "$1" in
    --apk-source) apk_source="${2:-}"; shift 2 ;;
    --apk-name) apk_name="${2:-}"; shift 2 ;;
    --tag) tag="${2:-}"; shift 2 ;;
    --version-code) version_code="${2:-}"; shift 2 ;;
    --version-name) version_name="${2:-}"; shift 2 ;;
    --checksums) checksums=1; shift ;;
    --print-checksums) print_checksums=1; shift ;;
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

[ -n "$apk_source" ] || fail "--apk-source is required"
[ -n "$apk_name" ] || fail "--apk-name is required"
[ -n "$tag" ] || fail "--tag is required"
[ -n "$version_code" ] || fail "--version-code is required"
[ -n "$version_name" ] || fail "--version-name is required"

if [ ! -f "$apk_source" ]; then
  fail "Signed release APK not found at $apk_source; signing was not configured."
fi

mkdir -p release-assets
cp "$apk_source" "release-assets/$apk_name"

metadata_args=(
  --output release-assets/build-metadata.json
  --version-code "$version_code"
  --version-name "$version_name"
  --tag "$tag"
  --commit "${GITHUB_SHA:-$(git rev-parse HEAD)}"
  --apk-name "$apk_name"
  --apk-path "release-assets/$apk_name"
  --workflow-run-id "${GITHUB_RUN_ID:-local}"
  --workflow-run-number "${GITHUB_RUN_NUMBER:-0}"
  --workflow-run-url "${GITHUB_SERVER_URL:-https://github.com}/${GITHUB_REPOSITORY:-local}/actions/runs/${GITHUB_RUN_ID:-local}"
)

if [ "$checksums" -eq 1 ]; then
  metadata_args+=(--checksums release-assets/checksums.txt)
fi

bash "$script_dir/write-build-metadata.sh" "${metadata_args[@]}"
ls -lh release-assets

if [ "$print_checksums" -eq 1 ]; then
  cat release-assets/checksums.txt
fi
