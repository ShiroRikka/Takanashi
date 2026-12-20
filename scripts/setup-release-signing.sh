#!/usr/bin/env bash
#
# Takanashi release signing setup wizard
#
# Usage:
#   ./scripts/setup-release-signing.sh [--repo OWNER/REPO] [--keystore PATH]
#                                      [--alias NAME] [--replace] [--help]
#
#   --repo OWNER/REPO  GitHub repository to configure (default: current gh repo)
#   --keystore PATH    where to keep the release keystore
#                      (default: ~/.android/takanashi-release.jks)
#   --alias NAME       key alias inside the keystore (default: takanashi)
#   --replace          allow regenerating the keystore when the target file
#                      already exists
#
# One-off standalone wizard: needs bash, keytool (from a JDK) and the gh CLI
# (authenticated with admin rights on the repository). It does not use Gradle
# or anything else from the build environment.
#
# What it does:
#   1. Checks prerequisites (gh auth, keytool, base64) and shows the target
#      repository, keystore path and alias.
#   2. Lists the four repository secrets the release workflows expect:
#      RELEASE_KEYSTORE_BASE64, RELEASE_STORE_PASSWORD, RELEASE_KEY_ALIAS,
#      RELEASE_KEY_PASSWORD, so you know what is already configured.
#   3. Generates the release keystore (RSA 4096, PKCS12) if needed. Passwords
#      are typed hidden and handed to keytool through the environment, never
#      on a command line or in shell history. Keep a backup of the keystore
#      and passwords: losing them breaks in-place updates for installed apps.
#   4. Uploads the four secrets with `gh secret set` (values piped on stdin).
#   5. Verifies with `gh secret list` that all four secrets are visible.
#
# Re-running is safe: existing secrets and an existing keystore are kept
# unless you confirm replacing them.

set -euo pipefail

# ──────────────────────────────────────────────────────────────────────────
# Wizard library: delightful, consistent UX, identical across every wizard.
# ──────────────────────────────────────────────────────────────────────────

if [[ -t 1 ]] && command -v tput >/dev/null 2>&1 && [[ "$(tput colors 2>/dev/null || echo 0)" -ge 8 ]]; then
  BOLD=$(tput bold || true); DIM=$(tput dim || printf '\033[2m'); RESET=$(tput sgr0 || true)
  BLUE=$(tput setaf 4 || true); GREEN=$(tput setaf 2 || true); YELLOW=$(tput setaf 3 || true)
else
  BOLD=""; DIM=""; RESET=""; BLUE=""; GREEN=""; YELLOW=""
fi

# Author sets this at the top of the stages section.
TOTAL_STAGES=0

_STAGE_INDEX=0
ENV_FILE="${ENV_FILE:-.env}"
WRITTEN_ENV=()    # KEYs written to ENV_FILE this run
WRITTEN_SECRET=() # secret NAMEs set this run
SKIPPED=()        # things we couldn't do (e.g. gh missing)

# _clear wipes the terminal so only the current step is on screen. No-op when
# output isn't a terminal, so piped logs stay readable.
_clear() {
  [[ -t 1 ]] || return 0
  if command -v tput >/dev/null 2>&1 && tput clear 2>/dev/null; then return 0; fi
  printf '\033[2J\033[3J\033[H'
}

# banner "Title" shows the opening frame: what this wizard does.
banner() {
  _clear
  printf '\n%s%s  %s%s\n' "$BOLD" "$BLUE" "$1" "$RESET"
  printf '%s  %s stages%s\n\n' "$DIM" "$TOTAL_STAGES" "$RESET"
  printf '%s  You answer the prompts; this wizard does the rest. Stop any time\n' "$DIM"
  printf '  with Ctrl-C and re-run later: existing secrets and keystores are kept\n'
  printf '  unless you choose to replace them.%s\n' "$RESET"
  pause "Ready to start?"
}

# stage "Name" clears the screen, then announces a stage and shows progress.
# Clearing keeps only the current step on screen.
stage() {
  _clear
  _STAGE_INDEX=$((_STAGE_INDEX + 1))
  printf '\n%s%s▸ Stage %s/%s · %s%s\n' \
    "$BOLD" "$BLUE" "$_STAGE_INDEX" "$TOTAL_STAGES" "$1" "$RESET"
}

# say "..." prints a plain instruction line.
say()  { printf '  %s\n' "$1"; }
# step "..." is a numbered-feeling action the human takes in the browser.
step() { printf '  %s•%s %s\n' "$BLUE" "$RESET" "$1"; }
note() { printf '  %s%s%s\n' "$DIM" "$1" "$RESET"; }
warn() { printf '  %s⚠ %s%s\n' "$YELLOW" "$1" "$RESET"; }

# open_url URL opens it in the human's browser, cross-platform incl. WSL.
open_url() {
  local url="$1"
  printf '  %s↗ opening%s %s\n' "$GREEN" "$RESET" "$url"
  { if   command -v wslview     >/dev/null 2>&1; then wslview "$url"
    elif command -v explorer.exe >/dev/null 2>&1; then explorer.exe "$url"
    elif command -v xdg-open    >/dev/null 2>&1; then xdg-open "$url"
    elif command -v open        >/dev/null 2>&1; then open "$url"
    else false; fi
  } >/dev/null 2>&1 || warn "couldn't open a browser, so visit it manually: $url"
}

# pause "msg" waits for the human to confirm they've done the manual part.
pause() {
  printf '  %s%s%s ' "$DIM" "${1:-Press Enter to continue}" "$RESET"
  read -r _ || true
}

# confirm "question" is a y/N gate; returns success on yes.
confirm() {
  local reply=""
  printf '  %s? %s [y/N] ' "$YELLOW" "$1"
  read -r reply || true
  [[ "$reply" =~ ^[Yy] ]]
}

# _existing KEY: current value of KEY in ENV_FILE, if any, with write_env's single
# quotes or a plain dotenv double-quoted value undone. Returns 1 when KEY isn't
# saved, and 2 when it's saved but can't be decoded, so the caller asks again.
_existing() {
  [[ -f "$ENV_FILE" ]] || return 1
  local line value sq="'\\''"; line=$(grep -E "^${1}=" "$ENV_FILE" | tail -n1) || return 1
  value="${line#*=}"
  if [[ "$value" == \'*\' ]]; then value="${value:1:${#value}-2}"; value="${value//"$sq"/\'}"
  elif [[ "$value" == \"*\" ]]; then
    value="${value:1:${#value}-2}"
    [[ "$value" == *[\\\$\"]* ]] && return 2   # escapes, $ or ": can't decode safely; ask again
  fi
  printf '%s' "$value"
}

# ask KEY "Prompt" reads a value into $KEY. Offers the existing .env value as
# a default on re-runs (Enter keeps it). Visible input (non-secret), edited
# with Readline. Fails at EOF with no input. A saved value it can't decode must
# be typed again: a bare Enter re-prompts.
ask() {
  local key="$1" prompt="$2" current input s=$'\001' e=$'\002' p rc=0 existing_rc=0
  current=$(_existing "$key") || existing_rc=$?
  # Readline needs the colour codes wrapped in \001..\002 to place the cursor.
  p="  $s$BOLD$e$prompt$s$RESET$e "
  [[ -n "$current" ]] && p+="$s$DIM$e[Enter keeps current]$s$RESET$e "
  while :; do
    input=""
    read -e -r -p "$p" input || rc=1
    (( existing_rc == 2 && !rc )) && [[ -z "$input" ]] || break
    warn "couldn't read the saved $key in $ENV_FILE, so enter it again"
  done
  if (( rc )) && [[ -z "$input" ]]; then return 1; fi
  [[ -z "$input" && -n "$current" ]] && input="$current"
  printf -v "$key" '%s' "$input"
}

# ask_secret KEY "Prompt" is like ask, but input is hidden.
ask_secret() {
  local key="$1" prompt="$2" current input rc=0 existing_rc=0
  current=$(_existing "$key") || existing_rc=$?
  while :; do
    if [[ -n "$current" ]]; then
      printf '  %s%s%s %s[Enter keeps current]%s ' "$BOLD" "$prompt" "$RESET" "$DIM" "$RESET"
    else
      printf '  %s%s%s ' "$BOLD" "$prompt" "$RESET"
    fi
    input=""
    read -rs input || rc=1
    printf '\n'
    (( existing_rc == 2 && !rc )) && [[ -z "$input" ]] || break
    warn "couldn't read the saved $key in $ENV_FILE, so enter it again"
  done
  if (( rc )) && [[ -z "$input" ]]; then return 1; fi
  [[ -z "$input" && -n "$current" ]] && input="$current"
  printf -v "$key" '%s' "$input"
}

# write_env KEY VALUE upserts KEY='VALUE' into ENV_FILE (replaces any existing
# line) and sets $KEY. Idempotent. Creates ENV_FILE at mode 0600; writes through
# a symlink and keeps an existing file's mode.
write_env() {
  local key="$1" value="$2" tmp sq="'\\''"
  [[ -e "$ENV_FILE" ]] || (umask 077 && : > "$ENV_FILE")
  tmp=$(mktemp)
  grep -vE "^${key}=" "$ENV_FILE" > "$tmp" || true
  printf "%s='%s'\n" "$key" "${value//\'/$sq}" >> "$tmp"
  cat "$tmp" > "$ENV_FILE"
  rm -f "$tmp"
  printf -v "$key" '%s' "$value"
  WRITTEN_ENV+=("$key")
  printf '  %s✓ wrote%s %s → %s\n' "$GREEN" "$RESET" "$key" "$ENV_FILE"
}

# set_secret NAME VALUE sets a GitHub Actions repo secret via gh. Falls back
# to a warning (and records it) if gh is unavailable or unauthenticated.
set_secret() {
  local name="$1" value="$2"
  if command -v gh >/dev/null 2>&1 && gh auth status >/dev/null 2>&1; then
    if printf '%s' "$value" | gh secret set "$name" >/dev/null 2>&1; then
      WRITTEN_SECRET+=("$name")
      printf '  %s✓ set%s GitHub secret %s\n' "$GREEN" "$RESET" "$name"
      return
    fi
  fi
  SKIPPED+=("GitHub secret $name (set it manually: gh secret set $name)")
  warn "skipped GitHub secret $name: gh not ready; set it later"
}

# set_var NAME VALUE sets a GitHub Actions repo variable (non-secret).
set_var() {
  local name="$1" value="$2"
  if command -v gh >/dev/null 2>&1 && gh auth status >/dev/null 2>&1; then
    if gh variable set "$name" --body "$value" >/dev/null 2>&1; then
      printf '  %s✓ set%s GitHub variable %s\n' "$GREEN" "$RESET" "$name"
      return
    fi
  fi
  SKIPPED+=("GitHub variable $name")
  warn "skipped GitHub variable $name, gh not ready; set it later"
}

# finish clears, then shows a closing summary of everything configured.
finish() {
  _clear
  printf '\n%s%s  ✓ Setup complete%s\n' "$BOLD" "$GREEN" "$RESET"
  (( ${#WRITTEN_ENV[@]} ))    && note "wrote ${#WRITTEN_ENV[@]} value(s) to $ENV_FILE: ${WRITTEN_ENV[*]}"
  (( ${#WRITTEN_SECRET[@]} )) && note "set ${#WRITTEN_SECRET[@]} GitHub secret(s): ${WRITTEN_SECRET[*]}"
  if (( ${#SKIPPED[@]} )); then
    printf '\n'; warn "still to do by hand:"
    for s in "${SKIPPED[@]}"; do note "  - $s"; done
  fi
  printf '\n'
}

# ──────────────────────────────────────────────────────────────────────────
# STAGES: release signing setup. One stage() per step.
# Keep every stage inside run_wizard and the last line as is: bash then parses
# the whole file before the first prompt, so an edit mid-run can't break it.
# ──────────────────────────────────────────────────────────────────────────

# The four repository secrets read by the release workflows.
SECRET_NAMES=(
  RELEASE_KEYSTORE_BASE64
  RELEASE_STORE_PASSWORD
  RELEASE_KEY_ALIAS
  RELEASE_KEY_PASSWORD
)

usage() {
  cat <<'EOF'
Usage: ./scripts/setup-release-signing.sh [--repo OWNER/REPO] [--keystore PATH]
                                          [--alias NAME] [--replace] [--help]

  --repo OWNER/REPO  GitHub repository to configure (default: current gh repo)
  --keystore PATH    where to keep the release keystore
                     (default: ~/.android/takanashi-release.jks)
  --alias NAME       key alias inside the keystore (default: takanashi)
  --replace          allow regenerating the keystore when the target file
                     already exists
  --help             show this help

Generates a release keystore if needed and writes the four repository secrets
RELEASE_KEYSTORE_BASE64, RELEASE_STORE_PASSWORD, RELEASE_KEY_ALIAS and
RELEASE_KEY_PASSWORD with `gh secret set`, then verifies them with
`gh secret list`. Needs bash, keytool (JDK) and an authenticated gh CLI; no
Gradle or repo build environment is required.
EOF
}

# contains NEEDLE ITEM...: succeeds when NEEDLE equals one of the items.
# Safe with an empty list on every bash version (including 3.2 under set -u).
contains() {
  local needle="$1" item
  shift
  for item in "$@"; do
    [[ "$item" == "$needle" ]] && return 0
  done
  return 1
}

# ask_hidden VAR "Prompt" reads a hidden value into $VAR. Fails at EOF with no
# input.
ask_hidden() {
  local var="$1" prompt="$2" input="" rc=0
  printf '  %s%s%s ' "$BOLD" "$prompt" "$RESET"
  read -rs input || rc=1
  printf '\n'
  if (( rc )) && [[ -z "$input" ]]; then return 1; fi
  printf -v "$var" '%s' "$input"
}

# secret_value NAME: prints the value of one of the four secrets. Reads the
# variables set by the stages below; never writes them to disk.
secret_value() {
  case "$1" in
    RELEASE_KEYSTORE_BASE64) printf '%s' "$base64_value" ;;
    RELEASE_STORE_PASSWORD)  printf '%s' "$store_pass" ;;
    RELEASE_KEY_ALIAS)       printf '%s' "$alias_name" ;;
    RELEASE_KEY_PASSWORD)    printf '%s' "$key_pass" ;;
    *) return 1 ;;
  esac
}

run_wizard() {
  local repo_arg="" keystore="" alias_name="takanashi" replace=0
  while (( $# )); do
    case "$1" in
      --repo)     repo_arg="${2:-}"; shift 2 ;;
      --keystore) keystore="${2:-}"; shift 2 ;;
      --alias)    alias_name="${2:-}"; shift 2 ;;
      --replace)  replace=1; shift ;;
      --help|-h)  usage; return 0 ;;
      *)          warn "unknown option: $1 (try --help)"; return 2 ;;
    esac
  done

  # The default keystore lives outside the repository so it can never be
  # committed by accident.
  if [[ -z "$keystore" ]]; then
    if [[ -z "${HOME:-}" ]]; then
      warn "HOME is not set; pass --keystore PATH"
      return 1
    fi
    keystore="$HOME/.android/takanashi-release.jks"
  fi
  if [[ -z "$alias_name" ]]; then
    warn "alias must not be empty"
    return 2
  fi

  # --repo is passed to gh through GH_REPO so every gh call in the library and
  # in the stages targets the same repository.
  if [[ -n "$repo_arg" ]]; then
    export GH_REPO="$repo_arg"
  fi

  TOTAL_STAGES=5

  banner "Takanashi release signing setup"

  # ── Stage 1: prerequisites ───────────────────────────────────────────────
  stage "Prerequisites"
  local missing=0
  if command -v gh >/dev/null 2>&1; then
    if gh auth status >/dev/null 2>&1; then
      note "gh CLI authenticated"
    else
      warn "gh CLI is not authenticated: run 'gh auth login' first"
      missing=1
    fi
  else
    warn "gh CLI not found: install it from https://cli.github.com/"
    missing=1
  fi
  if command -v keytool >/dev/null 2>&1; then
    note "keytool available"
  else
    warn "keytool not found: install a JDK (for example Temurin 21) and put it on PATH"
    missing=1
  fi
  for tool in base64 tr cmp; do
    if ! command -v "$tool" >/dev/null 2>&1; then
      warn "$tool not found on PATH"
      missing=1
    fi
  done
  if (( missing )); then
    warn "install the missing tools above and re-run this wizard"
    return 1
  fi
  if [[ -n "$repo_arg" ]]; then
    say "Repository: $repo_arg"
  else
    say "Repository: current gh repository (pass --repo OWNER/REPO to override)"
  fi
  say "Keystore:   $keystore"
  say "Alias:      $alias_name"
  pause "Press Enter to check existing secrets..."

  # ── Stage 2: existing secrets ────────────────────────────────────────────
  stage "Existing secrets"
  local -a existing_secrets=() configured=() missing_secrets=()
  local secret_list="" name=""
  if secret_list=$(gh secret list --json name -q '.[].name' 2>/dev/null); then
    while IFS= read -r name; do
      [[ -n "$name" ]] && existing_secrets+=("$name")
    done <<< "$secret_list"
  else
    warn "could not list repository secrets; will still try to set them"
  fi
  for name in "${SECRET_NAMES[@]}"; do
    if contains "$name" ${existing_secrets[@]+"${existing_secrets[@]}"}; then
      configured+=("$name")
    else
      missing_secrets+=("$name")
    fi
  done
  if (( ${#configured[@]} )); then
    step "already configured: ${configured[*]}"
  fi
  if (( ${#missing_secrets[@]} )); then
    step "not configured yet: ${missing_secrets[*]}"
  fi
  if (( ${#configured[@]} )); then
    say "Configured secrets are replaced only when you confirm it below, and"
    say "the keystore is regenerated only when you confirm it. Regenerating"
    say "the keystore breaks in-place updates for apps signed with the old key."
    pause "Press Enter to continue..."
  else
    note "No signing secrets configured yet; this run sets all four."
  fi

  # ── Stage 3: release keystore ────────────────────────────────────────────
  stage "Release keystore"
  local store_pass="" key_pass="" generate_keystore=1 keystore_existed=0
  if [[ -f "$keystore" ]]; then
    keystore_existed=1
    step "keystore already exists: $keystore"
    if (( replace )); then
      warn "--replace was given: the existing keystore will be overwritten"
      generate_keystore=1
    elif confirm "Regenerate the keystore? (No keeps the existing file)"; then
      generate_keystore=1
    else
      generate_keystore=0
    fi
  else
    step "no keystore at $keystore yet; it will be generated"
  fi

  if (( generate_keystore )); then
    if (( keystore_existed )); then
      warn "overwriting $keystore: keep a backup if you might need the old key"
      pause "Press Enter to continue..."
    fi
    while :; do
      ask_hidden store_pass "Store password (hidden): " || { warn "aborted"; return 1; }
      if [[ -z "$store_pass" ]]; then
        warn "store password must not be empty"
        continue
      fi
      if (( ${#store_pass} < 6 )); then
        warn "store password must be at least 6 characters (keytool minimum)"
        continue
      fi
      break
    done
    # PKCS12 keystores use one password for the keystore and the key, so the
    # key password is the same; both secrets get this value.
    key_pass="$store_pass"
    note "PKCS12 uses one password for the keystore and the key"

    local keystore_dir=""
    keystore_dir="$(dirname "$keystore")"
    if [[ ! -d "$keystore_dir" ]]; then
      mkdir -p -- "$keystore_dir"
    fi
    # Generate next to the target and move into place only on success, so a
    # failed keytool run never leaves a half-written keystore behind.
    local tmp_keystore="$keystore.tmp.$$"
    step "generating $keystore (RSA 4096, PKCS12, valid 10000 days)"
    # Passwords reach keytool through the environment (visible only to this
    # user, unlike command-line arguments) and never touch the shell history.
    if ! (
      umask 077
      KS_GEN_STORE_PASS="$store_pass" KS_GEN_KEY_PASS="$key_pass" \
        keytool -genkeypair \
          -keystore "$tmp_keystore" -alias "$alias_name" \
          -keyalg RSA -keysize 4096 -validity 10000 \
          -dname "CN=Takanashi Release, O=ShiroRikka, C=CN" \
          -storetype PKCS12 \
          -storepass:env KS_GEN_STORE_PASS -keypass:env KS_GEN_KEY_PASS >/dev/null 2>&1
    ); then
      rm -f -- "$tmp_keystore"
      warn "keytool failed to generate the keystore"
      return 1
    fi
    mv -f -- "$tmp_keystore" "$keystore"
    chmod 600 -- "$keystore" 2>/dev/null || true
    note "generated $keystore"
  else
    step "keeping the existing keystore; enter its passwords to verify and upload it"
    local unlocked=0
    while (( ! unlocked )); do
      ask_hidden store_pass "Store password of the existing keystore (hidden): " || { warn "aborted"; return 1; }
      if [[ -z "$store_pass" ]]; then
        warn "store password must not be empty"
        continue
      fi
      while :; do
        ask_hidden key_pass "Key password of the existing keystore (hidden, Enter = same as store password): " || { warn "aborted"; return 1; }
        [[ -z "$key_pass" ]] && key_pass="$store_pass"
        if KS_CHECK_STORE_PASS="$store_pass" KS_CHECK_KEY_PASS="$key_pass" \
            keytool -certreq -keystore "$keystore" -alias "$alias_name" \
              -storepass:env KS_CHECK_STORE_PASS -keypass:env KS_CHECK_KEY_PASS >/dev/null 2>&1; then
          unlocked=1
          break
        fi
        if [[ "$key_pass" != "$store_pass" ]]; then
          warn "PKCS12 uses one password for the keystore and the key; press Enter to reuse the store password"
          continue
        fi
        warn "could not unlock alias '$alias_name' with that password"
        break
      done
    done
    note "existing keystore unlocked"
  fi

  # ── Stage 4: set secrets ─────────────────────────────────────────────────
  stage "Set GitHub secrets"
  local base64_value=""
  step "base64-encoding $keystore"
  base64_value="$(base64 < "$keystore" | tr -d '\r\n')"
  if [[ -z "$base64_value" ]]; then
    warn "base64 encoding came out empty"
    return 1
  fi
  if ! printf '%s' "$base64_value" | base64 -d | cmp -s - "$keystore"; then
    warn "base64 round-trip check failed; the keystore was not uploaded"
    return 1
  fi
  note "keystore base64: ${#base64_value} characters (round-trip verified)"

  for name in "${SECRET_NAMES[@]}"; do
    if contains "$name" ${configured[@]+"${configured[@]}"}; then
      if confirm "Secret $name is already configured; replace it?"; then
        set_secret "$name" "$(secret_value "$name")"
      else
        note "kept existing secret $name"
      fi
    else
      set_secret "$name" "$(secret_value "$name")"
    fi
  done

  # ── Stage 5: verify ──────────────────────────────────────────────────────
  stage "Verify secrets"
  local verified_list=""
  if ! verified_list=$(gh secret list 2>/dev/null); then
    printf '\n%s%s  ✗ Setup incomplete%s\n' "$BOLD" "$YELLOW" "$RESET"
    warn "gh secret list failed; verify by hand with: gh secret list"
    SKIPPED+=("verify secrets with: gh secret list")
    finish
    return 1
  fi
  local -a still_missing=()
  for name in "${SECRET_NAMES[@]}"; do
    if printf '%s\n' "$verified_list" | awk '{print $1}' | grep -Fxq -- "$name"; then
      printf '  %s✓%s %s\n' "$GREEN" "$RESET" "$name"
    else
      printf '  %s✗%s %s\n' "$YELLOW" "$RESET" "$name"
      still_missing+=("$name")
    fi
  done
  if (( ${#still_missing[@]} )); then
    printf '\n%s%s  ✗ Setup incomplete%s\n' "$BOLD" "$YELLOW" "$RESET"
    warn "missing after upload: ${still_missing[*]}"
    warn "re-run the wizard or set them by hand with: gh secret set <NAME>"
    printf '\n'
    return 1
  fi
  note "all four secrets are visible in gh secret list"

  finish
}

run_wizard "$@"; exit
