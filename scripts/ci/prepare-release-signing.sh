#!/usr/bin/env bash
#
# Validate the release signing secrets, decode the release keystore to a
# temporary file and verify that the password and alias open it.
#
# Expects RELEASE_KEYSTORE_BASE64, RELEASE_STORE_PASSWORD, RELEASE_KEY_ALIAS
# and RELEASE_KEY_PASSWORD in the environment. When GITHUB_ENV is set, exports
# RELEASE_KEYSTORE_FILE for the Gradle build step.

set -euo pipefail

missing=()
for name in RELEASE_KEYSTORE_BASE64 RELEASE_STORE_PASSWORD RELEASE_KEY_ALIAS RELEASE_KEY_PASSWORD; do
  if [ -z "${!name:-}" ]; then
    missing+=("$name")
  fi
done
if [ "${#missing[@]}" -gt 0 ]; then
  echo "::error::Missing required release signing secrets: ${missing[*]}. Configure all four release signing secrets before running this workflow." >&2
  exit 1
fi

keystore_file="${RELEASE_KEYSTORE_FILE:-${RUNNER_TEMP:-/tmp}/signing/release.keystore}"
mkdir -p "$(dirname "$keystore_file")"
if ! printf '%s' "$RELEASE_KEYSTORE_BASE64" | base64 --decode > "$keystore_file" 2>/dev/null; then
  echo "::error::RELEASE_KEYSTORE_BASE64 is not valid base64; re-run the signing setup script to update the secret." >&2
  exit 1
fi
chmod 600 "$keystore_file" 2>/dev/null || true

if ! keytool -list -keystore "$keystore_file" -storepass "$RELEASE_STORE_PASSWORD" -alias "$RELEASE_KEY_ALIAS" > /dev/null 2>&1; then
  echo "::error::Release keystore could not be opened with RELEASE_STORE_PASSWORD and RELEASE_KEY_ALIAS; check the signing secrets." >&2
  exit 1
fi

echo "Release keystore decoded and verified at $keystore_file"
if [ -n "${GITHUB_ENV:-}" ]; then
  echo "RELEASE_KEYSTORE_FILE=$keystore_file" >> "$GITHUB_ENV"
fi
