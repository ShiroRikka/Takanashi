#!/usr/bin/env bash
#
# Write build-metadata.json for a GitHub Release asset (and optionally a
# sha256sum-compatible checksums.txt next to it), then print the APK SHA-256.
#
# Usage:
#   scripts/ci/write-build-metadata.sh \
#     --output FILE --version-code N --version-name X --tag TAG --commit SHA \
#     --apk-name NAME --apk-path PATH \
#     --workflow-run-id ID --workflow-run-number NUM --workflow-run-url URL \
#     [--checksums FILE]
#
# Requires python3 (preinstalled on GitHub-hosted runners).

set -euo pipefail

output=""
checksums=""
version_code=""
version_name=""
tag=""
commit=""
apk_name=""
apk_path=""
run_id=""
run_number=""
run_url=""

while [ $# -gt 0 ]; do
  case "$1" in
    --output) output="${2:-}"; shift 2 ;;
    --checksums) checksums="${2:-}"; shift 2 ;;
    --version-code) version_code="${2:-}"; shift 2 ;;
    --version-name) version_name="${2:-}"; shift 2 ;;
    --tag) tag="${2:-}"; shift 2 ;;
    --commit) commit="${2:-}"; shift 2 ;;
    --apk-name) apk_name="${2:-}"; shift 2 ;;
    --apk-path) apk_path="${2:-}"; shift 2 ;;
    --workflow-run-id) run_id="${2:-}"; shift 2 ;;
    --workflow-run-number) run_number="${2:-}"; shift 2 ;;
    --workflow-run-url) run_url="${2:-}"; shift 2 ;;
    *)
      echo "::error::Unknown argument: $1" >&2
      exit 2
      ;;
  esac
done

for pair in \
  "output:$output" \
  "version-code:$version_code" \
  "version-name:$version_name" \
  "tag:$tag" \
  "commit:$commit" \
  "apk-name:$apk_name" \
  "apk-path:$apk_path"; do
  name="${pair%%:*}"
  value="${pair#*:}"
  if [ -z "$value" ]; then
    echo "::error::Missing required argument --$name" >&2
    exit 2
  fi
done

if ! [[ "$version_code" =~ ^[0-9]+$ ]] || [ "$version_code" -le 0 ]; then
  echo "::error::--version-code must be a positive integer, got '$version_code'" >&2
  exit 2
fi

if [ ! -f "$apk_path" ]; then
  echo "::error::APK not found: $apk_path" >&2
  exit 1
fi

mkdir -p "$(dirname "$output")"

python3 - \
  "$apk_path" \
  "$output" \
  "$checksums" \
  "$version_code" \
  "$version_name" \
  "$tag" \
  "$commit" \
  "$apk_name" \
  "$run_id" \
  "$run_number" \
  "$run_url" <<'PY'
import hashlib
import json
import os
import sys
from datetime import datetime, timezone

(
    apk_path,
    output,
    checksums,
    version_code,
    version_name,
    tag,
    commit,
    apk_name,
    run_id,
    run_number,
    run_url,
) = sys.argv[1:12]

digest = hashlib.sha256()
with open(apk_path, "rb") as apk:
    for chunk in iter(lambda: apk.read(1024 * 1024), b""):
        digest.update(chunk)
sha256 = digest.hexdigest()
size_bytes = os.path.getsize(apk_path)

metadata = {
    "schemaVersion": 1,
    "versionCode": int(version_code),
    "versionName": version_name,
    "tag": tag,
    "commit": commit,
    "workflowRunId": run_id,
    "workflowRunNumber": run_number,
    "workflowRunUrl": run_url,
    "builtAt": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
    "apk": apk_name,
    "apkSha256": sha256,
    "artifacts": [
        {
            "name": apk_name,
            "sha256": sha256,
            "sizeBytes": size_bytes,
        }
    ],
}

with open(output, "w", encoding="utf-8", newline="\n") as handle:
    json.dump(metadata, handle, ensure_ascii=False, indent=2)
    handle.write("\n")

if checksums:
    with open(checksums, "w", encoding="utf-8", newline="\n") as handle:
        handle.write(f"{sha256}  {apk_name}\n")

print(sha256)
PY
