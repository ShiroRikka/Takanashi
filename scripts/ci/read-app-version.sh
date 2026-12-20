#!/usr/bin/env bash
#
# Read versionName and versionCode from the defaultConfig block of
# app/build.gradle.kts.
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

# Print the value of FIELD (versionName or versionCode) from the defaultConfig
# block, tracking nested braces so later buildTypes/signingConfigs blocks or
# earlier decoy assignments are ignored.
extract_default_config_field() {
  local field="$1"
  awk -v field="$field" '
    BEGIN { in_block = 0; depth = 0 }
    !in_block && /^[[:space:]]*defaultConfig[[:space:]]*\{/ {
      in_block = 1
      depth = 1
      next
    }
    in_block {
      if (depth == 1) {
        if (field == "versionName" && $0 ~ /^[[:space:]]*versionName[[:space:]]*=[[:space:]]*"[^"]+"/) {
          value = $0
          sub(/^[[:space:]]*versionName[[:space:]]*=[[:space:]]*"/, "", value)
          sub(/".*$/, "", value)
          print value
          exit
        }
        if (field == "versionCode" && $0 ~ /^[[:space:]]*versionCode[[:space:]]*=[[:space:]]*[0-9]+/) {
          value = $0
          sub(/^[[:space:]]*versionCode[[:space:]]*=[[:space:]]*/, "", value)
          sub(/[^0-9].*$/, "", value)
          print value
          exit
        }
      }
      opens = gsub(/\{/, "{")
      closes = gsub(/\}/, "}")
      depth += opens - closes
      if (depth <= 0) {
        exit
      }
    }
  ' "$gradle_file"
}

version_name=$(extract_default_config_field versionName)
version_code=$(extract_default_config_field versionCode)

if [ -z "$version_name" ]; then
  echo "::error::Could not read versionName from defaultConfig in $gradle_file" >&2
  exit 1
fi
if [ -z "$version_code" ]; then
  echo "::error::Could not read versionCode from defaultConfig in $gradle_file" >&2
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
