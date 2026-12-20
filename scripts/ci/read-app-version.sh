#!/usr/bin/env bash
#
# Read versionName and versionCode from app/build.gradle.kts.
#
# Usage:
#   scripts/ci/read-app-version.sh [GRADLE_FILE]
#
# Prints `version_name=...` and `version_code=...`; when GITHUB_OUTPUT is set
# the same lines are appended there so later workflow steps can use them as
# step outputs.

set -euo pipefail

gradle_file="${1:-app/build.gradle.kts}"

if [ ! -f "$gradle_file" ]; then
  echo "::error::Gradle file not found: $gradle_file" >&2
  exit 1
fi

version_name=$(sed -nE 's/^[[:space:]]*versionName[[:space:]]*=[[:space:]]*"([^"]+)".*/\1/p' "$gradle_file" | head -n 1)
version_code=$(sed -nE 's/^[[:space:]]*versionCode[[:space:]]*=[[:space:]]*([0-9]+).*/\1/p' "$gradle_file" | head -n 1)

if [ -z "$version_name" ]; then
  echo "::error::Could not read versionName from $gradle_file" >&2
  exit 1
fi
if [ -z "$version_code" ]; then
  echo "::error::Could not read versionCode from $gradle_file" >&2
  exit 1
fi

echo "version_name=$version_name"
echo "version_code=$version_code"

if [ -n "${GITHUB_OUTPUT:-}" ]; then
  {
    echo "version_name=$version_name"
    echo "version_code=$version_code"
  } >> "$GITHUB_OUTPUT"
fi
