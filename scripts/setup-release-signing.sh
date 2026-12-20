#!/usr/bin/env bash
#
# Takanashi 发布签名配置向导
#
# 用法：
#   ./scripts/setup-release-signing.sh [--repo OWNER/REPO] [--keystore PATH]
#                                      [--alias NAME] [--replace] [--help]
#
#   --repo OWNER/REPO  要配置的 GitHub 仓库（默认：当前 gh 仓库）
#   --keystore PATH    发布 keystore 的保存路径
#                      （默认：~/.android/takanashi-release.jks）
#   --alias NAME       keystore 内的密钥别名（默认：takanashi）
#   --replace          当目标文件已存在时允许重新生成 keystore
#   --help             显示本帮助
#
# 一次性独立向导：只需要 bash、keytool（来自 JDK）和 gh CLI
# （需已登录且对该仓库有管理员权限）。不依赖 Gradle 或仓库里的构建环境。
#
# 它做什么（共 5 个阶段）：
#   1. 前置检查：检查 gh 登录状态、keytool、base64、tr 和 cmp，并显示目标
#      仓库、keystore 路径和别名。
#   2. 已有 secret：列出发布工作流需要的四个仓库 secret 中哪些已经配置：
#      RELEASE_KEYSTORE_BASE64、RELEASE_STORE_PASSWORD、RELEASE_KEY_ALIAS、
#      RELEASE_KEY_PASSWORD。
#   3. 发布 keystore：需要时生成发布 keystore（RSA 4096，PKCS12），否则
#      解锁已有的 keystore。密码输入时不回显，并通过环境变量传给 keytool，
#      绝不出现在命令行或 shell 历史中。请务必备份 keystore 和密码：一旦
#      丢失，已安装的应用将无法进行覆盖升级。
#   4. 写入 GitHub secret：对 keystore 做 base64 编码（并做往返校验），
#      然后用 `gh secret set`（值通过标准输入传入）上传这四个 secret。
#   5. 校验 secret：用 `gh secret list` 确认这四个 secret 都已可见。
#
# 重复运行是安全的：已有的 secret 和已有的 keystore 都会保留，除非你确认
# 替换它们。向导除 keystore 本身之外不会写入任何文件。

set -euo pipefail

# ──────────────────────────────────────────────────────────────────────────
# 向导辅助函数：终端样式与 run_wizard 用到的提示原语。
# ──────────────────────────────────────────────────────────────────────────

if [[ -t 1 ]] && command -v tput >/dev/null 2>&1 && [[ "$(tput colors 2>/dev/null || echo 0)" -ge 8 ]]; then
  BOLD=$(tput bold || true); DIM=$(tput dim || printf '\033[2m'); RESET=$(tput sgr0 || true)
  BLUE=$(tput setaf 4 || true); GREEN=$(tput setaf 2 || true); YELLOW=$(tput setaf 3 || true)
else
  BOLD=""; DIM=""; RESET=""; BLUE=""; GREEN=""; YELLOW=""
fi

TOTAL_STAGES=0
_STAGE_INDEX=0
WRITTEN_SECRET=() # 本次运行已写入的 secret 名称
SKIPPED=()        # 没能完成的事项（例如缺少 gh）

# _clear 清屏，让屏幕上只留下当前步骤。输出不是终端时不做任何事，
# 这样重定向到文件的日志依然可读。
_clear() {
  [[ -t 1 ]] || return 0
  if command -v tput >/dev/null 2>&1 && tput clear 2>/dev/null; then return 0; fi
  printf '\033[2J\033[3J\033[H'
}

# banner "标题" 显示开场画面：这个向导要做什么。
banner() {
  _clear
  printf '\n%s%s  %s%s\n' "$BOLD" "$BLUE" "$1" "$RESET"
  printf '%s  共 %s 个阶段%s\n\n' "$DIM" "$TOTAL_STAGES" "$RESET"
  printf '%s  本向导会配置 GitHub Actions 的发布签名密钥，让官方发布版 APK\n' "$DIM"
  printf '  使用固定密钥签名，从而能覆盖安装旧版本（保留数据、支持应用内更新）。\n'
  printf '  你只需回答下面的提问，其余交给向导完成。任何时候都可以按 Ctrl-C\n'
  printf '  中止，之后再重新运行：已有的 secret 和 keystore 都会保留，除非你\n'
  printf '  主动选择替换。%s\n' "$RESET"
  pause "准备好了吗？按回车开始"
}

# stage "名称" 清屏，然后宣布进入某个阶段并显示进度。
# 清屏是为了让屏幕上只留下当前步骤。
stage() {
  _clear
  _STAGE_INDEX=$((_STAGE_INDEX + 1))
  printf '\n%s%s▸ 阶段 %s/%s · %s%s\n' \
    "$BOLD" "$BLUE" "$_STAGE_INDEX" "$TOTAL_STAGES" "$1" "$RESET"
}

# say "..." 打印一行普通说明。
say()  { printf '  %s\n' "$1"; }
# step "..." 是向导正在执行的动作（或刚查到的状态）。
step() { printf '  %s•%s %s\n' "$BLUE" "$RESET" "$1"; }
note() { printf '  %s%s%s\n' "$DIM" "$1" "$RESET"; }
warn() { printf '  %s⚠ %s%s\n' "$YELLOW" "$1" "$RESET"; }

# pause "提示" 等待用户确认已读完输出。
pause() {
  printf '  %s%s%s ' "$DIM" "${1:-按回车继续...}" "$RESET"
  read -r _ || true
}

# confirm "问题" 是 y/N 确认；回答 yes 时返回成功。
confirm() {
  local reply=""
  printf '  %s? %s [y/N] ' "$YELLOW" "$1"
  read -r reply || true
  [[ "$reply" =~ ^[Yy] ]]
}

# set_secret NAME VALUE 通过 gh 设置一个 GitHub Actions 仓库 secret。
# 如果 gh 不可用或未登录，则改为给出警告并记录下来。
set_secret() {
  local name="$1" value="$2"
  if command -v gh >/dev/null 2>&1 && gh auth status >/dev/null 2>&1; then
    if printf '%s' "$value" | gh secret set "$name" >/dev/null 2>&1; then
      WRITTEN_SECRET+=("$name")
      printf '  %s✓ 已写入%s GitHub secret %s\n' "$GREEN" "$RESET" "$name"
      return
    fi
  fi
  SKIPPED+=("GitHub secret $name（请手动设置：gh secret set $name）")
  warn "已跳过 GitHub secret $name：gh 未就绪，请稍后手动设置"
}

# finish 清屏，然后显示已配置内容的收尾总结。
finish() {
  _clear
  printf '\n%s%s  ✓ 配置完成%s\n' "$BOLD" "$GREEN" "$RESET"
  (( ${#WRITTEN_SECRET[@]} )) && note "已写入 ${#WRITTEN_SECRET[@]} 个 GitHub secret：${WRITTEN_SECRET[*]}"
  if (( ${#SKIPPED[@]} )); then
    printf '\n'; warn "还需要手动完成："
    for s in "${SKIPPED[@]}"; do note "  - $s"; done
  fi
  printf '\n'
}

# ──────────────────────────────────────────────────────────────────────────
# 阶段：发布签名配置。每个阶段调用一次 stage()。
# 所有阶段都放在 run_wizard 里，并保持最后一行不变：bash 会在第一次提问前
# 解析完整个文件，因此运行中途修改脚本不会破坏执行。
# ──────────────────────────────────────────────────────────────────────────

# 发布工作流读取的四个仓库 secret。
SECRET_NAMES=(
  RELEASE_KEYSTORE_BASE64
  RELEASE_STORE_PASSWORD
  RELEASE_KEY_ALIAS
  RELEASE_KEY_PASSWORD
)

usage() {
  cat <<'EOF'
用法：./scripts/setup-release-signing.sh [--repo OWNER/REPO] [--keystore PATH]
                                         [--alias NAME] [--replace] [--help]

  --repo OWNER/REPO  要配置的 GitHub 仓库（默认：当前 gh 仓库）
  --keystore PATH    发布 keystore 的保存路径
                     （默认：~/.android/takanashi-release.jks）
  --alias NAME       keystore 内的密钥别名（默认：takanashi）
  --replace          当目标文件已存在时允许重新生成 keystore
  --help             显示本帮助

需要时会生成发布 keystore，并用 `gh secret set` 写入四个仓库 secret：
RELEASE_KEYSTORE_BASE64、RELEASE_STORE_PASSWORD、RELEASE_KEY_ALIAS 和
RELEASE_KEY_PASSWORD，随后用 `gh secret list` 校验它们。
只需要 bash、keytool（JDK）和已登录的 gh CLI，不需要 Gradle 或仓库的构建环境。
EOF
}

# contains NEEDLE ITEM...：当 NEEDLE 等于其中某一项时返回成功。
# 在所有 bash 版本（包括 set -u 下的 3.2）都能安全处理空列表。
contains() {
  local needle="$1" item
  shift
  for item in "$@"; do
    [[ "$item" == "$needle" ]] && return 0
  done
  return 1
}

# ask_hidden VAR "提示" 把隐藏输入读入 $VAR。遇到 EOF 且无输入时失败。
ask_hidden() {
  local var="$1" prompt="$2" input="" rc=0
  printf '  %s%s%s ' "$BOLD" "$prompt" "$RESET"
  read -rs input || rc=1
  printf '\n'
  if (( rc )) && [[ -z "$input" ]]; then return 1; fi
  printf -v "$var" '%s' "$input"
}

# secret_value NAME：打印四个 secret 中某一个的值。读取下面各阶段设置的
# 变量，绝不写入磁盘。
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
      *)          warn "未知选项：$1（可试用 --help 查看帮助）"; return 2 ;;
    esac
  done

  # 默认 keystore 放在仓库之外，这样永远不会被误提交。
  if [[ -z "$keystore" ]]; then
    if [[ -z "${HOME:-}" ]]; then
      warn "HOME 未设置，请用 --keystore PATH 指定路径"
      return 1
    fi
    keystore="$HOME/.android/takanashi-release.jks"
  fi
  if [[ -z "$alias_name" ]]; then
    warn "别名不能为空"
    return 2
  fi

  # --repo 通过 GH_REPO 传给 gh，这样所有 gh 调用都指向同一个仓库。
  if [[ -n "$repo_arg" ]]; then
    export GH_REPO="$repo_arg"
  fi

  TOTAL_STAGES=5

  banner "Takanashi 发布签名配置向导"

  # ── 阶段 1：前置检查 ─────────────────────────────────────────────────────
  stage "前置检查"
  say "先检查本机是否具备所需工具和登录状态；缺什么下面会提示怎么补。"
  local missing=0
  if command -v gh >/dev/null 2>&1; then
    if gh auth status >/dev/null 2>&1; then
      note "gh CLI 已登录"
    else
      warn "gh CLI 尚未登录：请先执行 'gh auth login'"
      missing=1
    fi
  else
    warn "未找到 gh CLI：请从 https://cli.github.com/ 安装"
    missing=1
  fi
  if command -v keytool >/dev/null 2>&1; then
    note "keytool 可用"
  else
    warn "未找到 keytool：请安装 JDK（例如 Temurin 21）并把它加入 PATH"
    missing=1
  fi
  for tool in base64 tr cmp; do
    if ! command -v "$tool" >/dev/null 2>&1; then
      warn "PATH 中未找到 $tool"
      missing=1
    fi
  done
  if (( missing )); then
    warn "请先补齐上面缺失的工具（或完成 gh 登录），然后重新运行本向导"
    return 1
  fi
  if [[ -n "$repo_arg" ]]; then
    say "目标仓库：$repo_arg"
  else
    say "目标仓库：当前 gh 仓库（可用 --repo OWNER/REPO 指定）"
  fi
  say "keystore： $keystore"
  say "密钥别名： $alias_name"
  pause "按回车查看已有的 secret..."

  # ── 阶段 2：已有 secret ──────────────────────────────────────────────────
  stage "检查已有 secret"
  say "发布工作流需要四个仓库 secret：keystore 的 base64 内容、keystore 密码、"
  say "密钥别名和密钥密码。下面先看看哪些已经配置好，避免重复设置。"
  local -a existing_secrets=() configured=() missing_secrets=()
  local secret_list="" name=""
  if secret_list=$(gh secret list --json name -q '.[].name' 2>/dev/null); then
    while IFS= read -r name; do
      [[ -n "$name" ]] && existing_secrets+=("$name")
    done <<< "$secret_list"
  else
    warn "无法列出仓库 secret；仍会继续尝试写入"
  fi
  for name in "${SECRET_NAMES[@]}"; do
    if contains "$name" ${existing_secrets[@]+"${existing_secrets[@]}"}; then
      configured+=("$name")
    else
      missing_secrets+=("$name")
    fi
  done
  if (( ${#configured[@]} )); then
    step "已配置：${configured[*]}"
  fi
  if (( ${#missing_secrets[@]} )); then
    step "尚未配置：${missing_secrets[*]}"
  fi
  if (( ${#configured[@]} )); then
    say "已配置的 secret 只有在下面明确确认后才会被覆盖，keystore 也只有在你"
    say "确认后才会重新生成。重新生成 keystore 会导致用旧密钥签名的已安装应用"
    say "无法覆盖升级，请谨慎。"
    pause "按回车继续..."
  else
    note "目前还没有任何签名 secret，本次运行会写入全部四个。"
  fi

  # ── 阶段 3：发布 keystore ────────────────────────────────────────────────
  stage "发布 keystore"
  say "keystore 就是应用的签名密钥文件：Android 用它证明新版应用来自同一作者，"
  say "从而允许覆盖安装。请务必连同密码一起备份；丢失后已安装的应用将无法"
  say "通过官方包升级。"
  say "输入密码时不会回显（隐藏输入），且密码只通过环境变量传给 keytool，"
  say "不会出现在命令行或 shell 历史中。"
  local store_pass="" key_pass="" generate_keystore=1 keystore_existed=0
  if [[ -f "$keystore" ]]; then
    keystore_existed=1
    step "keystore 已存在：$keystore"
    if (( replace )); then
      warn "已指定 --replace：现有 keystore 将被覆盖"
      generate_keystore=1
    elif confirm "是否重新生成 keystore？（回答 N 则保留现有文件）"; then
      generate_keystore=1
    else
      generate_keystore=0
    fi
  else
    step "尚不存在 keystore：$keystore，将新建一个"
  fi

  if (( generate_keystore )); then
    if (( keystore_existed )); then
      warn "即将覆盖 $keystore：如果需要旧密钥请先备份"
      pause "按回车继续..."
    fi
    say "请设置 keystore 密码（至少 6 个字符）。PKCS12 格式的 keystore 只使用"
    say "一个密码同时保护 keystore 和密钥，因此下面的密钥密码与它相同。"
    while :; do
      ask_hidden store_pass "keystore 密码（输入不显示）：" || { warn "已中止"; return 1; }
      if [[ -z "$store_pass" ]]; then
        warn "keystore 密码不能为空"
        continue
      fi
      if (( ${#store_pass} < 6 )); then
        warn "keystore 密码至少 6 个字符（keytool 的最低要求）"
        continue
      fi
      break
    done
    # PKCS12 keystore 对 keystore 和密钥使用同一个密码，所以密钥密码与之
    # 相同；两个 secret 都会得到这个值。
    key_pass="$store_pass"
    note "PKCS12 格式的 keystore 与密钥共用同一个密码"

    local keystore_dir=""
    keystore_dir="$(dirname "$keystore")"
    if [[ ! -d "$keystore_dir" ]]; then
      mkdir -p -- "$keystore_dir"
    fi
    # 先在目标旁边生成，成功后才移动到目标位置，这样 keytool 失败时不会
    # 留下写了一半的 keystore。
    local tmp_keystore="$keystore.tmp.$$"
    step "正在生成 $keystore（RSA 4096，PKCS12，有效期 10000 天）"
    # 密码通过环境变量传给 keytool（只有当前用户可见，不像命令行参数那样
    # 暴露给其他进程），也不会进入 shell 历史。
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
      warn "keytool 生成 keystore 失败"
      return 1
    fi
    mv -f -- "$tmp_keystore" "$keystore"
    chmod 600 -- "$keystore" 2>/dev/null || true
    note "已生成 $keystore"
  else
    step "保留现有 keystore；请输入它的密码以校验并上传"
    say "这里需要输入该 keystore 原有的密码，用于验证能否解锁它。"
    say "密钥密码可直接按回车表示与 keystore 密码相同。"
    local unlocked=0
    while (( ! unlocked )); do
      ask_hidden store_pass "现有 keystore 的密码（输入不显示）：" || { warn "已中止"; return 1; }
      if [[ -z "$store_pass" ]]; then
        warn "keystore 密码不能为空"
        continue
      fi
      while :; do
        ask_hidden key_pass "现有 keystore 的密钥密码（输入不显示，回车＝同 keystore 密码）：" || { warn "已中止"; return 1; }
        [[ -z "$key_pass" ]] && key_pass="$store_pass"
        if KS_CHECK_STORE_PASS="$store_pass" KS_CHECK_KEY_PASS="$key_pass" \
            keytool -certreq -keystore "$keystore" -alias "$alias_name" \
              -storepass:env KS_CHECK_STORE_PASS -keypass:env KS_CHECK_KEY_PASS >/dev/null 2>&1; then
          unlocked=1
          break
        fi
        if [[ "$key_pass" != "$store_pass" ]]; then
          warn "PKCS12 的 keystore 与密钥共用同一个密码；请按回车复用 keystore 密码"
          continue
        fi
        warn "无法用该密码解锁别名 '$alias_name'"
        break
      done
    done
    note "已解锁现有 keystore"
  fi

  # ── 阶段 4：写入 secret ──────────────────────────────────────────────────
  stage "写入 GitHub secret"
  say "GitHub secret 只接受文本，所以先把 keystore 文件做 base64 编码（并校验"
  say "编解码往返一致），再把四个 secret 上传到仓库："
  say "  RELEASE_KEYSTORE_BASE64  keystore 的 base64 内容"
  say "  RELEASE_STORE_PASSWORD   keystore 密码"
  say "  RELEASE_KEY_ALIAS        密钥别名"
  say "  RELEASE_KEY_PASSWORD     密钥密码"
  local base64_value=""
  step "正在对 $keystore 做 base64 编码"
  base64_value="$(base64 < "$keystore" | tr -d '\r\n')"
  if [[ -z "$base64_value" ]]; then
    warn "base64 编码结果为空"
    return 1
  fi
  if ! printf '%s' "$base64_value" | base64 -d | cmp -s - "$keystore"; then
    warn "base64 往返校验失败；keystore 未上传"
    return 1
  fi
  note "keystore base64：${#base64_value} 个字符（往返校验通过）"

  for name in "${SECRET_NAMES[@]}"; do
    if contains "$name" ${configured[@]+"${configured[@]}"}; then
      if confirm "secret $name 已存在，是否替换？"; then
        set_secret "$name" "$(secret_value "$name")"
      else
        note "已保留原有 secret $name"
      fi
    else
      set_secret "$name" "$(secret_value "$name")"
    fi
  done

  # ── 阶段 5：校验 ─────────────────────────────────────────────────────────
  stage "校验 secret"
  say "最后确认四个 secret 都已经出现在仓库里，避免发布时缺项。"
  local verified_list=""
  if ! verified_list=$(gh secret list 2>/dev/null); then
    printf '\n%s%s  ✗ 配置未完成%s\n' "$BOLD" "$YELLOW" "$RESET"
    warn "gh secret list 执行失败；请手动确认：gh secret list"
    SKIPPED+=("用 gh secret list 校验 secret")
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
    printf '\n%s%s  ✗ 配置未完成%s\n' "$BOLD" "$YELLOW" "$RESET"
    warn "上传后仍缺失：${still_missing[*]}"
    warn "请重新运行本向导，或手动设置：gh secret set <NAME>"
    printf '\n'
    return 1
  fi
  note "四个 secret 都已出现在 gh secret list 中"

  finish
}

run_wizard "$@"; exit
