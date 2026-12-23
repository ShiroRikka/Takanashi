#!/usr/bin/env bash
# 机械性风格守卫（判断类规则见 CODING_STANDARDS.md）；CI 与本地都可运行。
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.."

fail=0

# 1. 许可证由仓库根 LICENSE 覆盖，源文件不添加逐文件头部（避免只给部分新文件加 SPDX）。
#    检查脚本自身的匹配模式也含该词，排除自己；其余 kt/xml/sh 全量检查。
while IFS= read -r file; do
  if grep -q "SPDX-License-Identifier" "$file"; then
    echo "style: remove per-file SPDX header: $file" >&2
    fail=1
  fi
done < <(git ls-files | grep -E '\.(kt|xml|sh)$' | grep -vx "scripts/ci/check-style.sh" || true)

# 2. 播放页图标统一来自 Material Symbols 组合库，经 PlayerIcons.kt 映射；不落 drawable 副本。
while IFS= read -r file; do
  echo "style: icon drawables must go through PlayerIcons.kt, not res/drawable: $file" >&2
  fail=1
done < <(git ls-files 'app/src/main/res/drawable/materialsymbols_*' || true)

# 3. local.properties 保持本地未跟踪，避免把本机 SDK 路径提交进仓库。
if git ls-files --error-unmatch local.properties >/dev/null 2>&1; then
  echo "style: local.properties must stay untracked" >&2
  fail=1
fi

if [ "$fail" -ne 0 ]; then
  exit 1
fi
echo "style check passed"
