#!/usr/bin/env bash
#
# Find the previous official (non-draft, non-prerelease) GitHub Release before
# the current tag and read its versionCode from the release asset
# build-metadata.json.
#
# Usage:
#   scripts/ci/find-previous-release.sh CURRENT_TAG
#
# Requires the gh CLI (GH_TOKEN set) and python3. When GITHUB_OUTPUT is set,
# writes previous_tag, previous_version_code and previous_version_name there.
# No previous official release is not an error: the outputs are left empty.
#
# When the previous official release has no build-metadata.json asset (for
# example a manually created release), falls back to its vX.Y.Z tag as
# previous_version_name so the versionName comparison still catches downgrades.

set -euo pipefail

current_tag="${1:-}"
if [ -z "$current_tag" ]; then
  echo "::error::Usage: $0 CURRENT_TAG" >&2
  exit 2
fi

fail() {
  echo "::error::$1" >&2
  exit 1
}

tmpdir=$(mktemp -d)
trap 'rm -rf "$tmpdir"' EXIT

gh release list \
  --limit 100 \
  --json tagName,isDraft,isPrerelease,publishedAt,createdAt \
  > "$tmpdir/releases.json"

previous_tag=$(python3 - "$current_tag" "$tmpdir/releases.json" <<'PY'
import json
import sys

current_tag, releases_path = sys.argv[1], sys.argv[2]
with open(releases_path, encoding="utf-8") as handle:
    releases = json.load(handle)
official = [
    release
    for release in releases
    if not release.get("isDraft")
    and not release.get("isPrerelease")
    and release.get("tagName")
    and release["tagName"] != current_tag
]
official.sort(
    key=lambda release: release.get("publishedAt") or release.get("createdAt") or "",
    reverse=True,
)
print(official[0]["tagName"] if official else "")
PY
)

previous_version_code=""
previous_version_name=""

if [ -n "$previous_tag" ]; then
  echo "Previous official release: $previous_tag"
  assets=$(gh release view "$previous_tag" --json assets --jq '.assets[].name')
  if printf '%s\n' "$assets" | grep -qx 'build-metadata.json'; then
    if ! gh release download "$previous_tag" \
      --pattern 'build-metadata.json' \
      --dir "$tmpdir" \
      --clobber; then
      fail "Could not download build-metadata.json from previous official release '$previous_tag'."
    fi
    parsed=$(python3 - "$tmpdir/build-metadata.json" <<'PY'
import json
import sys

with open(sys.argv[1], encoding="utf-8") as handle:
    metadata = json.load(handle)
version_code = metadata.get("versionCode")
version_name = (metadata.get("versionName") or "").strip()
if not isinstance(version_code, int) or isinstance(version_code, bool) or version_code <= 0:
    print("")
    sys.exit(0)
print(f"{version_code}\t{version_name}")
PY
)
    if [ -z "$parsed" ]; then
      fail "build-metadata.json in previous official release '$previous_tag' has no valid versionCode; cannot verify that the new versionCode is greater."
    fi
    previous_version_code="${parsed%%$'\t'*}"
    previous_version_name="${parsed#*$'\t'}"
    echo "Previous official release versionCode: $previous_version_code"
  elif [[ "$previous_tag" =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
    previous_version_name="${previous_tag#v}"
    echo "::warning::Previous official release '$previous_tag' has no build-metadata.json asset; falling back to versionName comparison against $previous_version_name."
  else
    fail "Previous official release '$previous_tag' has no build-metadata.json asset and its tag is not vX.Y.Z; cannot verify versionCode monotonicity."
  fi
else
  echo "No previous official release found; this is the first official release."
fi

if [ -n "${GITHUB_OUTPUT:-}" ]; then
  {
    echo "previous_tag=$previous_tag"
    echo "previous_version_code=$previous_version_code"
    echo "previous_version_name=$previous_version_name"
  } >> "$GITHUB_OUTPUT"
fi
