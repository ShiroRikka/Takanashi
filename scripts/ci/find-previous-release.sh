#!/usr/bin/env bash
#
# Find the previous official (non-draft, non-prerelease) GitHub Release for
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
# "Previous" means the official release with the highest versionCode in its
# build-metadata.json, not the most recently published one. Releases without
# build-metadata.json (for example manually created releases) are excluded
# from the versionCode comparison. When no official release has a usable
# build-metadata.json asset, falls back to comparing the highest vX.Y.Z tag
# as previous_version_name so downgrades are still caught.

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

# One line per candidate official release (excluding CURRENT_TAG):
#   tagName <TAB> publishedAt
python3 - "$current_tag" "$tmpdir/releases.json" > "$tmpdir/candidates.txt" <<'PY'
import json
import sys

sys.stdout.reconfigure(newline="\n") if hasattr(sys.stdout, "reconfigure") else None

current_tag, releases_path = sys.argv[1], sys.argv[2]
with open(releases_path, encoding="utf-8") as handle:
    releases = json.load(handle)
seen = set()
for release in releases:
    if release.get("isDraft") or release.get("isPrerelease"):
        continue
    tag = release.get("tagName")
    if not tag or tag == current_tag or tag in seen:
        continue
    seen.add(tag)
    published = release.get("publishedAt") or release.get("createdAt") or ""
    print(f"{tag}\t{published}")
PY

# Parse versionCode/versionName from a build-metadata.json file; prints
# "version_code<TAB>version_name" or nothing when versionCode is invalid.
parse_metadata() {
  python3 - "$1" <<'PY'
import json
import sys

sys.stdout.reconfigure(newline="\n") if hasattr(sys.stdout, "reconfigure") else None

with open(sys.argv[1], encoding="utf-8") as handle:
    metadata = json.load(handle)
version_code = metadata.get("versionCode")
version_name = (metadata.get("versionName") or "").strip()
if not isinstance(version_code, int) or isinstance(version_code, bool) or version_code <= 0:
    sys.exit(0)
print(f"{version_code}\t{version_name}")
PY
}

: > "$tmpdir/valid.tsv"       # version_code, published_at, tag, version_name
: > "$tmpdir/invalid.tsv"     # published_at, tag (metadata asset, invalid versionCode)
: > "$tmpdir/no-metadata.tsv" # published_at, tag (no metadata asset)

while IFS=$'\t' read -r tag published; do
  tag="${tag%$'\r'}"
  published="${published%$'\r'}"
  [ -n "$tag" ] || continue
  assets=$(gh release view "$tag" --json assets --jq '.assets[].name' | tr -d '\r')
  if printf '%s\n' "$assets" | grep -qx 'build-metadata.json'; then
    asset_dir="$tmpdir/metadata/$tag"
    mkdir -p "$asset_dir"
    if ! gh release download "$tag" \
      --pattern 'build-metadata.json' \
      --dir "$asset_dir" \
      --clobber; then
      fail "Could not download build-metadata.json from official release '$tag'."
    fi
    parsed=$(parse_metadata "$asset_dir/build-metadata.json")
    if [ -n "$parsed" ]; then
      version_code="${parsed%%$'\t'*}"
      version_name="${parsed#*$'\t'}"
      printf '%s\t%s\t%s\t%s\n' "$version_code" "$published" "$tag" "$version_name" >> "$tmpdir/valid.tsv"
    else
      printf '%s\t%s\n' "$published" "$tag" >> "$tmpdir/invalid.tsv"
    fi
  else
    printf '%s\t%s\n' "$published" "$tag" >> "$tmpdir/no-metadata.tsv"
  fi
done < "$tmpdir/candidates.txt"

# Selection result: status<TAB>tag<TAB>version_code<TAB>version_name
selection=$(python3 - "$tmpdir/valid.tsv" "$tmpdir/invalid.tsv" "$tmpdir/no-metadata.tsv" 2>"$tmpdir/warnings.txt" <<'PY'
import sys

sys.stdout.reconfigure(newline="\n") if hasattr(sys.stdout, "reconfigure") else None

valid_path, invalid_path, no_metadata_path = sys.argv[1:4]

def read_rows(path, width):
    rows = []
    with open(path, encoding="utf-8") as handle:
        for line in handle:
            line = line.rstrip("\r\n")
            if not line:
                continue
            parts = [part.strip("\r") for part in line.split("\t")]
            parts += [""] * (width - len(parts))
            rows.append(parts[:width])
    return rows

def version_parts(tag):
    if not tag.startswith("v"):
        return None
    segments = tag[1:].split(".")
    if len(segments) != 3 or any(not segment.isdigit() for segment in segments):
        return None
    return [int(segment) for segment in segments]

valid = read_rows(valid_path, 4)
invalid = read_rows(invalid_path, 2)
if valid:
    code, published, tag, name = max(
        valid,
        key=lambda row: (int(row[0]), row[1], row[2]),
    )
    if invalid:
        skipped = ", ".join(row[1] for row in sorted(invalid))
        print(f"warn\t{skipped}\t\t", file=sys.stderr)
    print(f"ok\t{tag}\t{code}\t{name}")
    sys.exit(0)

if invalid:
    published, tag = max(invalid, key=lambda row: (row[0], row[1]))
    print(f"invalid\t{tag}\t\t")
    sys.exit(0)

no_metadata = read_rows(no_metadata_path, 2)
named = []
for published, tag in no_metadata:
    parts = version_parts(tag)
    if parts is not None:
        named.append((parts, published, tag))
if named:
    parts, published, tag = max(named, key=lambda item: (item[0], item[1], item[2]))
    print(f"fallback\t{tag}\t\t{'.'.join(str(part) for part in parts)}")
    sys.exit(0)

if no_metadata:
    published, tag = max(no_metadata, key=lambda row: (row[0], row[1]))
    print(f"no-tag-version\t{tag}\t\t")
    sys.exit(0)

print("none\t\t\t")
PY
)

while IFS=$'\t' read -r kind detail _ _; do
  if [ "$kind" = "warn" ]; then
    echo "::warning::Ignoring official release(s) with unusable build-metadata.json versionCode: $detail."
  fi
done < "$tmpdir/warnings.txt"

status="${selection%%$'\t'*}"
rest="${selection#*$'\t'}"
previous_tag="${rest%%$'\t'*}"
rest="${rest#*$'\t'}"
previous_version_code="${rest%%$'\t'*}"
previous_version_name="${rest#*$'\t'}"

case "$status" in
  ok)
    echo "Previous official release: $previous_tag"
    echo "Previous official release versionCode: $previous_version_code"
    ;;
  invalid)
    fail "build-metadata.json in official release '$previous_tag' has no valid versionCode; cannot verify that the new versionCode is greater."
    ;;
  fallback)
    echo "Previous official release: $previous_tag"
    echo "::warning::No official release has a usable build-metadata.json asset; falling back to versionName comparison against $previous_version_name."
    ;;
  no-tag-version)
    fail "Official release '$previous_tag' has no build-metadata.json asset and its tag is not vX.Y.Z; cannot verify versionCode monotonicity."
    ;;
  none)
    previous_tag=""
    previous_version_code=""
    previous_version_name=""
    echo "No previous official release found; this is the first official release."
    ;;
  *)
    fail "Internal error: unexpected selection status '$status'."
    ;;
esac

if [ -n "${GITHUB_OUTPUT:-}" ]; then
  {
    echo "previous_tag=$previous_tag"
    echo "previous_version_code=$previous_version_code"
    echo "previous_version_name=$previous_version_name"
  } >> "$GITHUB_OUTPUT"
fi
