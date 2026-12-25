# 应用内更新走 GitHub 正式 Release（WorkManager 下载 + SHA-256 校验）

应用此前没有任何自身更新能力。现在确定：**应用更新** 以 GitHub 正式 Release（`ShiroRikka/Takanashi` 的非预发布 Release）为唯一来源，稳定通道用 `releases/latest` 检查；版本判断优先比 Release 资产 `build-metadata.json` 中的 `versionCode`，缺失时回退到 `versionName` 的 `x.y.z` 数值比较。用户在更新弹窗点「下载更新」后，由 WorkManager 前台任务在后台下载 APK（HTTP Range 断点续传、SHA-256 校验），完成后经 FileProvider 拉起系统安装器；弹窗提供「跳过此版本」，自动检查遇到同一版本不再提示、更高版本重新提示、手动检查不受跳过约束。自动检查在冷启动约 2 秒后每进程执行一次、失败静默、首次启动的规则仓库引导期间不执行；「我的」页「关于」区提供手动检查与自动检查开关。

镜像链 `gh-proxy.org → tvv.tw` 只做传输加速、不参与信任：**digest 只认直连 GitHub API 返回的值**，镜像 API 仅用于在直连失败时提示版本；拿不到直连 digest 时本次检查失败并静默，下次启动重试。检查更新与下载共用同一镜像清单（两者都能代理 API）。下载候选按「官方直连优先 → 镜像链」排序：下载复用的 OkHttp 客户端连接 / 读 / 写超时统一 5s，直连 5s 内连不上、或下载失败 / 读超时 / 断流时按镜像链回退；已下载的 `.part` 保留并带 HTTP Range 跨候选续传；大小或 SHA-256 不匹配属永久失败，不切换候选。仅当直连 digest 存在时才允许下载并在安装前校验 SHA-256；不存在时不提供任何下载入口。

发布侧：`x.y.z` 语义化版本与单调递增的 `versionCode` 由发版工作流计算并写回 `app/build.gradle.kts`（见 [ADR-0010](./0010-automated-version-bump.md)）；发布前仍校验标签等于 `v` + `versionName` 且 `versionCode` 大于上一正式 Release，用 release keystore 签名构建，产出 APK、`checksums.txt` 与 `build-metadata.json` 并创建正式 Release。现有滚动 `latest-build` 构建改用同一 release keystore 签名，不再作为更新源。

## Considered Options

- **沿用滚动 `latest-build` 作为更新源**：被否决——该包是 debug 签名，与正式版签名不一致无法覆盖安装；且每次构建覆盖同一标签，没有单调的版本序列，无法判断新旧。
- **只检查并打开 Release 页由浏览器下载**：被否决——用户需自行在浏览器完成下载与安装，多步操作且容易下错资产。
- **信任镜像 API 返回的 digest**：被否决——能控制镜像响应的一方可以同时伪造 APK 与 digest，校验形同虚设；镜像只应影响可达性，不应影响信任。
- **在应用内引入镜像选择、更新来源诊断与构建证明验证**：被否决——超出本应用需要，更新链路只保留检查、下载、校验、安装四步。
- **只支持 `latest-build` 的测试通道**：被否决——第一版只做稳定通道，待签名统一后再考虑。

## Consequences

- 新增 WorkManager 依赖；manifest 新增 `REQUEST_INSTALL_PACKAGES` 权限与 FileProvider（缓存目录 `app_update/`）。
- 发版前必须配置 release keystore 与密码到 GitHub Secrets（`RELEASE_KEYSTORE_BASE64`、`RELEASE_STORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD`）；未配置时发布工作流与 `latest-build` 构建失败，避免产出签名不一致的包。
- 滚动 `latest-build` 的标签只在首次构建时创建，之后只更新同一个 Release 的名称、正文与资产，不再随构建移动：移动标签会让每个本地克隆在 `git fetch` 时反复报标记冲突，且标签位置本来就与滚动包无关。
- 首个正式版为 `v1.0.0`、`versionCode = 2`（现有 `versionCode = 1` 的 `latest-build` 为 debug 签名，切换后需卸载重装一次）。
- 直连 GitHub API 不可达时不会弹出任何更新提示（镜像只能提示版本、无法下载），属于有意的可用性取舍。
- 更新检查、版本比较、资产选择、校验判定、安装动作、更新说明解析与跳过版本逻辑均为纯函数并有 JVM 单测；下载与安装本身不做自动化测试。
