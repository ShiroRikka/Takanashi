# 发版由工作流算版本号，人只选发版级别

版本号（`x.y.z` 的 `versionName` 与单调递增的 `versionCode`）此前完全靠人手改 `app/build.gradle.kts` 再手推 `v*` 标签，发布工作流只做校验、不改写（见 [ADR-0009](./0009-app-self-update.md)）。现在确定：常规发版改为在 `main` 上手动触发一次发布工作流，由人从 `patch` / `minor` / `major` 里选 **发版级别**；工作流据此把 `versionName` 升一级、`versionCode` 加一、改写 `app/build.gradle.kts`，跑单测与 release keystore 签名构建，**全部成功之后**才把版本提交与 `v*` 标签推上 `main` 并创建正式 Release。`push: tags v*` 触发器保留为手工补发入口，版本号以仓库中的文件为准，工作流不改动仓库。发布说明（Release body）由工作流按"上一正式版本 → 本次"的提交生成，它在应用内更新弹窗里可见，因此不再包含内部合并信息。

## Considered Options

- **每次推送 `main` 就自动发一个正式版本**：被否决——发版时机是产品决策而非合并的副作用，用户更新弹窗会被频繁打爆，`versionCode` 也消耗过快；本仓库提交前缀不统一（大量 `Merge ticket/xxx` 与裸中文提交），靠 conventional commits 推断发版级别会推断错。
- **保留手写版本号，只加一个把标签和文件对齐的机器人**：被否决——手写 `versionCode` 的漂移才是真正的失败来源，`validate-release.sh` 拦下来的全是这种；对齐只能是补救，不是自动化。
- **版本号完全由 git 派生**（`versionName` = 最近标签，`versionCode` = 提交数）：被否决——破坏滚动 `latest-build` 与正式版本共用同一份版本号的语义，并要重写 `read-app-version.sh` 与 `validate-release.sh`。
- **`versionCode` 用时间戳或工作流 run number**：被否决——丢掉 ADR-0009 要的"可读的单调版本序列"。
- **拆成"改号工作流 + 标签触发的发布工作流"两个工作流**：被否决——用 `GITHUB_TOKEN` 推送的标签不会触发其它工作流（GitHub 的防递归规则），这条接力链必然断，除非引入 PAT；把计算、构建、推送、发布放在同一个工作流里，失败点集中、日志可查。

## Consequences

- 工作流需要 `contents: write`；`main` 没有分支保护，版本提交与标签直接推送到 `main`。
- 用 `GITHUB_TOKEN` 推送的提交不会触发 `android-release.yml`，所以版本提交之后滚动 `latest-build` 要等下一次人工推送才重建。`latest-build` 继续与正式版本共用同一份 `versionName` / `versionCode`，保证覆盖安装不会触发 `INSTALL_FAILED_VERSION_DOWNGRADE`。
- 失败即无痕：提交与标签都在构建成功之后才推送，重跑同一次发版会算出同一个版本号。若标签已推送而 Release 未生成，重跑发版会因标签已存在而报错，此时用手工补发入口（推 `v*` 标签）。
- 发版必须在 `main` 上触发；从其它分支触发会直接报错退出。
- 发版前仍必须配好 release keystore 的四个 Secrets，缺失时工作流照旧失败。
- 新增 `scripts/ci/resolve-release-version.sh`、`scripts/ci/bump-app-version.sh`、`scripts/ci/write-release-notes.sh`；`validate-release.sh` 与 `read-app-version.sh` 不变，两条触发路径都照常校验。
