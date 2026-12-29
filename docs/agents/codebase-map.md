# Codebase Map

单模块 Android 应用（`:app`，包 `com.github.shirorikka.takanashi`）。先读 `GLOSSARY.md` 与相关 `docs/adr/`；本文件只做导航，不重复领域定义。

## 分层约定

- **纯逻辑**：`ui/player/PlayerLogic.kt`（播放状态机/进度/自动下一集）、`ui/player/PlayerChromePolicy.kt`（显隐谓词/断点）、`ui/cast/CastLogic.kt`（投屏状态与方式说明）、`data/user/PlayProgress.kt`、`data/speed/LineSpeedTest.kt`。无 Android 依赖，JVM 单测直接覆盖。
- **控制器**：`ui/player/PlayerController.kt`、`ui/cast/CastController.kt`、`ui/settings/SettingsController.kt`、`ui/detail/DetailController.kt` 等持有 `StateFlow`，通过构造参数注入协程作用域、时钟、存储与协议接缝（`DlnaCastApi`、`RelayProxy`、`SourceApi`、`UserDataStore`）。
- **组合根**：`TakanashiApplication.kt` 持有进程级状态（唯一的 `UserDataStore`、`RuleStore`、`AdFilterPreference`、装配进程级 `JupnpDlnaCastApi` 与 `LocalRelayProxy` 单例的 `CastController`，以及 `AppUpdateController`），启动时初始化广告过滤真源并一次性接线中转代理 provider；`MainActivity.kt` 从 Application 取用这些进程级依赖，并用本次 Activity 的一个父 `SupervisorJob` 派生后台（`Dispatchers.Default`）与主线程（`Dispatchers.Main.immediate`）作用域，显式注入创建的页面/功能控制器。Activity 旋转/重建不会重新创建进程级状态；`onDestroy()` 统一取消 Activity 父作用域（旧收集器与后台任务停止），`isFinishing` 时先调用进程级 `CastController.stop()` 取消发现并清理代理/控制点/投屏状态（含面板、设备列表等瞬态 UI）再取消作用域，非 `isFinishing` 重建不停止投屏；播放记录最终保存与设置/播放偏好等一次性用户数据写入脱离已取消的父 Job 运行至完成，避免退出丢失落盘。
- **存储**：`data/user/UserData.kt` 是 `@Serializable` 快照，默认字段用 `@EncodeDefault(NEVER)`（默认值不落 JSON）；`SharedPrefsUserDataStore` 负责读写，`InMemoryUserDataStore` 供测试。

## 按功能找文件

| 区域 | 入口与关键文件 |
| --- | --- |
| 播放页 UI | `ui/screens/PlayerScreen.kt`（组合根/ExoPlayer 创建/计时器）、`ui/screens/player/PlayerPanels.kt`（设置/选集/投屏 Sheet/更多 Popup）、`PlayerChrome.kt`（顶/底栏与投屏状态 chip）、`PlayerOverlays.kt`（覆盖层与轻提示胶囊）、`ui/player/PlayerIcons.kt`（图标枚举与落位） |
| 本机播放 | `ui/player/PlayerController.kt`（媒体源下发、播放记录、提示、投屏共存）、`AdFilterMediaSourceFactory.kt`（media3 HLS 解析适配）、`data/source/PlaybackUrls.kt`（`/play/<单段>` 补全 `/index.m3u8`） |
| 广告过滤 | `data/hls/HlsAdFilter.kt`（共享纯函数）、`data/user/AdFilterPreference.kt`（进程级单一真源，Application 持有并启动一次）、`data/cast/RelayAdFiltering.kt`（中转代理过滤与会话上报门） |
| 投屏 | `ui/cast/CastLogic.kt` + `CastController.kt`（进程级；`stop()` 统一取消发现、停止代理、通知并停止控制点、复位投屏状态与瞬态 UI，退出应用时由 `MainActivity` 在 `isFinishing` 下调用）、`data/cast/RelayProxy.kt` / `LocalRelayProxy.kt`（本机 HTTP 代理、播放列表改写、白名单）、`JupnpDlnaCastApi.kt`（直投控制点）、`RelayCastService.kt` |
| 用户数据 | `data/user/UserData.kt`、`SharedPrefsUserDataStore.kt`、`AdFilterPreference.kt`、`PlayProgress.kt`、`Favorite.kt`、`PlayRecord.kt` |
| 详情/线路测速 | `ui/detail/DetailController.kt`（多源详情并行加载、平铺/无法播放线路派生、URL 键测速结果）、`ui/screens/DetailScreen.kt`（平铺线路 + 无法播放折叠）、`data/detail/DetailRepository.kt`、`data/detail/PlayLines.kt`（`PlayLine.playable/unplayable`、`defaultLineIndex`）、`data/speed/LineSpeedTest.kt`（纯解析/评分/徽标）、`LineSpeedTestRunner.kt`（HLS 两阶段 + 直链单次 Range）、`OkHttpSpeedProbeClient.kt` |
| 搜索 | `data/search/SearchRepository.kt`、`SearchAggregation.kt`、`SearchRelevance.kt`、`ui/search/SearchController.kt` |
| 规则/更新 | `data/rule/*`、`ui/rules/*`、`data/update/*`、`ui/update/*` |

## 外部规则仓库与真实源核对

- 规则仓库的本地克隆通常在 `../TakanashiRules`，`index.json` 列出全部规则的 `id/name/api`。
- 核对真实 CMS 响应或线路形态：对规则 `api` 请求 `?ac=videolist&wd=<关键词>&pg=1` 取 `vod_id`，再请求 `?ac=videolist&ids=<vod_id>` 看 `vod_play_from` / `vod_play_url`（`?url=` 包装源按 `data/source/CmsUrls.kt` 拼参，请求头参考 `CmsUrls.BROWSER_USER_AGENT` + `Accept: application/json`）。

## 资源与文案

- 用户可见字符串集中在 `app/src/main/res/values/strings.xml`；格式串用 `%1$d` 等并配 `stringResource(id, arg)`。
- 图标来自 `com.composables:icons-material-symbols-rounded-filled-cmp`，经 `ui/player/PlayerIcons.kt` 的 `PlayerIconKind`/`PlayerIconSlot` 映射；`PlayerIconsTest` 锁定矢量数与落位数。播放页图标不新建 `res/drawable` 副本。
- 研究笔记在 `docs/research/`（如 `media3-ad-filter.md` 记录 media3 1.11.1 解析器接入点事实），改对应链路前先读。

## 测试与构建

- 单测在 `app/src/test/java/...`，JUnit4 + `kotlinx-coroutines-test`（`runTest`、`UnconfinedTestDispatcher`）；无 Turbine/MockWebServer。假体按目录放置（`ScriptedRelayProxy`、`FakePlayer`、`InMemoryUserDataStore`、`FakeSharedPreferences`）。
- `app/build.gradle.kts` 开启 `unitTests.isReturnDefaultValues = true`，media3 `MediaItem` 可在 JVM 构造；依赖 `android.net.Uri` 的 media3 解析器与 Compose UI 不做 JVM 单测。
- 命令：`./gradlew test`（全量）、`./gradlew test --tests "com.github.shirorikka.takanashi.data.hls.HlsAdFilterTest"`（单类）、`./gradlew lintDebug`（lint 门禁，CI 也运行）。
- 新建 worktree 后先跑 `scripts/setup-worktree.sh <worktree-path>` 复制 gitignored 的 `local.properties`。
- 评审判断规则见 `CODING_STANDARDS.md`；机械风格检查：`bash scripts/ci/check-style.sh`。
