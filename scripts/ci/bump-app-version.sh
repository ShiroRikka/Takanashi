#!/usr/bin/env bash
#
# Compute the next app version from a release level and rewrite versionName /
# versionCode in the defaultConfig block of app/build.gradle.kts.
#
# Usage:
#   scripts/ci/bump-app-version.sh --bump patch|minor|major \
#     [--gradle-file FILE] [--dry-run]
#
# Prints `version_name=...` and `version_code=...` (plus the previous values)
# and appends the same lines to GITHUB_OUTPUT when it is set.
#
# Rules:
#   - major: X.Y.Z -> (X+1).0.0
#   - minor: X.Y.Z -> X.(Y+1).0
#   - patch: X.Y.Z -> X.Y.(Z+1)
#   - versionCode always increments by one, keeping it monotonic with respect
#     to the previous official release (validate-release.sh checks that).
#
# The new tag `v<version_name>` must not exist yet: a retried run after a
# failure recomputes the same version, but a tag that was already pushed means
# the release left the building and a fresh dispatch would collide with it.
#
# --dry-run computes and prints without touching the gradle file.

set -euo pipefail

script_dir=$(cd -- "$(dirname -- "$0")" && pwd)

bump=""
gradle_file="app/build.gradle.kts"
dry_run=0

while [ $# -gt 0 ]; do
  case "$1" in
    --bump) bump="${2:-}"; shift 2 ;;
    --gradle-file) gradle_file="${2:-}"; shift 2 ;;
    --dry-run) dry_run=1; shift ;;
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

case "$bump" in
  patch | minor | major) ;;
  "") fail "--bump is required (patch, minor or major)." ;;
  *) fail "Unknown bump level '$bump'; expected patch, minor or major." ;;
esac

[ -f "$gradle_file" ] || fail "Gradle file not found: $gradle_file"

# Read the current version without letting read-app-version.sh append the old
# values to GITHUB_OUTPUT; only the new values may reach the step outputs.
current_output=$(GITHUB_OUTPUT= bash "$script_dir/read-app-version.sh" "$gradle_file")
previous_version_name=$(printf '%s\n' "$current_output" | sed -n 's/^version_name=//p')
previous_version_code=$(printf '%s\n' "$current_output" | sed -n 's/^version_code=//p')

version_name=$(python3 - "$previous_version_name" "$bump" <<'PY'
import sys

name, level = sys.argv[1], sys.argv[2]
parts = name.split(".")
if len(parts) != 3 or any(not part.isdigit() for part in parts):
    print(f"::error::versionName '{name}' must use the x.y.z format.", file=sys.stderr)
    sys.exit(1)
major, minor, patch = (int(part) for part in parts)
if level == "major":
    major, minor, patch = major + 1, 0, 0
elif level == "minor":
    minor, patch = minor + 1, 0
elif level == "patch":
    patch += 1
else:
    sys.exit(2)
print(f"{major}.{minor}.{patch}")
PY
)

if ! [[ "$previous_version_code" =~ ^[0-9]+$ ]]; then
  fail "versionCode '$previous_version_code' in $gradle_file is not a positive integer."
fi
version_code=$((previous_version_code + 1))
tag="v${version_name}"

# A retried dispatch after a failed build recomputes the same version, which is
# what we want. A tag that already exists means the release was already
# published, so bumping again would silently skip a version.
if git rev-parse --git-dir >/dev/null 2>&1; then
  if git rev-parse -q --verify "refs/tags/$tag" >/dev/null; then
    fail "Tag '$tag' already exists; refusing to reuse a version. Fetch the tags (git fetch --tags) and re-run, or bump the version by hand."
  fi
fi

if [ "$dry_run" -eq 0 ]; then
  # 按字节读写，保留原文件的行尾风格（仓库工作区是 CRLF、CI 检出是 LF），
  # 否则这版改动会把整个文件的换行符重写一遍。
  python3 - "$gradle_file" "$version_name" "$version_code" <<'PY'
import re
import sys

path, name, code = sys.argv[1], sys.argv[2], sys.argv[3]
with open(path, "rb") as handle:
    lines = handle.read().decode("utf-8").split("\n")

open_re = re.compile(r"^[ \t]*defaultConfig[ \t]*\{")
field_re = {
    "versionName": re.compile(r"^([ \t]*)versionName[ \t]*="),
    "versionCode": re.compile(r"^([ \t]*)versionCode[ \t]*="),
}
body = {
    "versionName": f'versionName = "{name}"',
    "versionCode": f"versionCode = {code}",
}

in_block = False
depth = 0
done = set()
for index, line in enumerate(lines):
    if not in_block:
        if open_re.match(line):
            in_block = True
            depth = 1
        continue
    if depth == 1:
        for field, pattern in field_re.items():
            if field in done:
                continue
            match = pattern.match(line)
            if match:
                suffix = "\r" if line.endswith("\r") else ""
                lines[index] = match.group(1) + body[field] + suffix
                done.add(field)
                break
        else:
            depth += line.count("{") - line.count("}")
            if depth <= 0:
                break
        continue
    depth += line.count("{") - line.count("}")
    if depth <= 0:
        break

missing = sorted(set(field_re) - done)
if missing:
    print(
        f"::error::Could not rewrite {', '.join(missing)} inside the defaultConfig block of {path}.",
        file=sys.stderr,
    )
    sys.exit(1)

with open(path, "wb") as handle:
    handle.write("\n".join(lines).encode("utf-8"))
PY
fi

echo "previous_version_name=$previous_version_name"
echo "previous_version_code=$previous_version_code"
echo "version_name=$version_name"
echo "version_code=$version_code"
echo "tag=$tag"

if [ -n "${GITHUB_OUTPUT:-}" ]; then
  {
    echo "previous_version_name=$previous_version_name"
    echo "previous_version_code=$previous_version_code"
    echo "version_name=$version_name"
    echo "version_code=$version_code"
    echo "tag=$tag"
  } >> "$GITHUB_OUTPUT"
fi
