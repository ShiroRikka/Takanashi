#!/usr/bin/env bash
#
# Validate an official release tag against the version in app/build.gradle.kts
# and the previous official release's versionCode.
#
# Usage:
#   scripts/ci/validate-release.sh \
#     --tag TAG --version-name NAME --version-code CODE \
#     [--previous-tag TAG --previous-version-code CODE \
#      --previous-version-name NAME]
#
# Exits non-zero with an ::error:: annotation explaining the reason on failure.
#
# versionCode is compared when the previous official release has a
# build-metadata.json versionCode; otherwise the comparison falls back to
# x.y.z numeric versionName comparison.

set -euo pipefail

tag=""
version_name=""
version_code=""
previous_tag=""
previous_version_code=""
previous_version_name=""

while [ $# -gt 0 ]; do
  case "$1" in
    --tag) tag="${2:-}"; shift 2 ;;
    --version-name) version_name="${2:-}"; shift 2 ;;
    --version-code) version_code="${2:-}"; shift 2 ;;
    --previous-tag) previous_tag="${2:-}"; shift 2 ;;
    --previous-version-code) previous_version_code="${2:-}"; shift 2 ;;
    --previous-version-name) previous_version_name="${2:-}"; shift 2 ;;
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

[ -n "$tag" ] || fail "--tag is required"
[ -n "$version_name" ] || fail "--version-name is required"
[ -n "$version_code" ] || fail "--version-code is required"

if ! [[ "$version_name" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
  fail "versionName '$version_name' in app/build.gradle.kts must use the x.y.z format (major.minor.patch)."
fi

if ! [[ "$version_code" =~ ^[0-9]+$ ]] || [ "$version_code" -le 0 ]; then
  fail "versionCode '$version_code' in app/build.gradle.kts must be a positive integer."
fi

expected_tag="v${version_name}"
if [ "$tag" != "$expected_tag" ]; then
  fail "Tag '$tag' does not match v + versionName from app/build.gradle.kts (expected '$expected_tag'). Update versionName or push the matching tag."
fi

if [ -n "$previous_version_code" ]; then
  if ! [[ "$previous_version_code" =~ ^[0-9]+$ ]]; then
    fail "Previous official release '${previous_tag:-?}' has no valid versionCode in its build-metadata.json; cannot verify that versionCode $version_code is greater."
  fi
  if [ "$version_code" -le "$previous_version_code" ]; then
    fail "versionCode $version_code is not greater than previous official release '${previous_tag:-?}' versionCode $previous_version_code. Bump versionCode in app/build.gradle.kts before tagging."
  fi
  echo "Release version validation passed: tag=$tag versionName=$version_name versionCode=$version_code (previous $previous_tag: versionCode $previous_version_code)"
elif [ -n "$previous_version_name" ]; then
  if ! python3 - "$version_name" "$previous_version_name" <<'PY'
import sys

def parts(value):
    value = value.strip().lstrip("vV")
    if not value:
        return None
    segments = value.split(".")
    if any(not segment.isdigit() for segment in segments):
        return None
    return [int(segment) for segment in segments]

current, previous = parts(sys.argv[1]), parts(sys.argv[2])
if current is None or previous is None:
    sys.exit(2)
size = max(len(current), len(previous))
current += [0] * (size - len(current))
previous += [0] * (size - len(previous))
sys.exit(0 if current > previous else 1)
PY
  then
    fail "versionName $version_name is not greater than previous official release '${previous_tag:-?}' versionName $previous_version_name. Bump versionName in app/build.gradle.kts before tagging."
  fi
  echo "Release version validation passed: tag=$tag versionName=$version_name (previous $previous_tag: versionName $previous_version_name)"
elif [ -n "$previous_tag" ]; then
  fail "Previous official release '$previous_tag' has neither versionCode nor a usable versionName; cannot verify that this release is newer."
else
  echo "Release version validation passed: tag=$tag versionName=$version_name versionCode=$version_code (no previous official release)"
fi
