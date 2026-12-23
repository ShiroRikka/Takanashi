#!/usr/bin/env bash
# 新建 worktree 的构建前置：把主检出里被 gitignore 的 local.properties 复制过去。
# 用法：scripts/setup-worktree.sh <worktree-path>
set -euo pipefail

if [ "$#" -ne 1 ]; then
  echo "usage: $0 <worktree-path>" >&2
  exit 2
fi

TARGET="$1"
if [ ! -d "$TARGET" ]; then
  echo "error: worktree path not found: $TARGET" >&2
  exit 1
fi

TARGET_ABS="$(cd "$TARGET" && pwd)"
if ! git -C "$TARGET_ABS" rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  echo "error: not a git worktree: $TARGET_ABS" >&2
  exit 1
fi

# 提交前护栏（check-style + 单测）：每个 worktree 都指向仓库内 hooks 目录
git -C "$TARGET_ABS" config core.hooksPath scripts/git-hooks

if [ -f "$TARGET_ABS/local.properties" ]; then
  echo "local.properties already present: $TARGET_ABS/local.properties"
  exit 0
fi

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# git worktree list 的第一项永远是主检出（非 worktree）。
PRIMARY="$(git -C "$SCRIPT_DIR/.." worktree list --porcelain | awk '/^worktree / {print substr($0, 10); exit}')"
if [ -n "$PRIMARY" ] && [ -f "$PRIMARY/local.properties" ]; then
  cp "$PRIMARY/local.properties" "$TARGET_ABS/local.properties"
  echo "copied local.properties from $PRIMARY to $TARGET_ABS"
  exit 0
fi

echo "warning: no local.properties found in primary checkout ($PRIMARY);" >&2
echo "         create $TARGET_ABS/local.properties with sdk.dir=<Android SDK path>" >&2
exit 1
