# Coding Standards（评审时读取）

本文件只放**判断类**规则，供评审代理（`code-review` 的 Standards 轴）核对。机械规则由检查脚本与单测负责，不要在这里重复：

- 快速风格检查：`bash scripts/ci/check-style.sh`（CI 也运行；逐文件 SPDX 头、图标 drawable、`local.properties` 跟踪）
- 单测：`./gradlew test`
- Android lint：`./gradlew lintDebug`（CI 也运行；error 阻断，warning 不阻断）
- 工作区导航：`docs/agents/codebase-map.md`

## 单一真源与显式注入

- 应用级共享状态/单例（`UserDataStore`、`RuleStore`、`AdFilterPreference`、`CastController` 等）由 `TakanashiApplication` 创建并持有；`AdFilterPreference` 在 Application 启动时只 `start()` 一次，中转代理的广告过滤开关 provider 也只接线一次。它们**显式注入** `SettingsController`、`PlayerController` 与中转代理 provider；controller/settings 构造函数不留“悄悄新建一份私有实例”的默认参数。
- 多个 UI 入口读同一个状态：同一界面不要同时复制 `StateFlow.collectAsState()` 与 `UiState` 字段两份开关值；选一层作为 UI 真源（现有偏好状态已镜像进 `PlayerUiState` 时，界面统一读 `state.*`）。
- 同值不触发副作用：切换开关前比较当前值；持久化失败不撤销本次会话已生效的值。
- 页面与功能控制器按 Activity 生命周期创建，但由 `MainActivity` 的同一个父 `SupervisorJob` 派生的作用域显式注入：后台控制器用 `Dispatchers.Default`，需要主线程回调的控制器用 `Dispatchers.Main.immediate`，不把所有控制器统一挪到主线程。`MainActivity.onDestroy()` 统一取消父作用域，不新增每个控制器的 `close()` 或仅包装作用域取消的浅模块。
- 退出应用（`isFinishing`）时先在 `MainActivity.onDestroy()` 调用进程级 `CastController.stop()` 统一取消设备发现、停止中转代理、通知并停止控制点、复位投屏状态（含面板、设备列表、发现中与提示等瞬态 UI 状态），再取消 Activity 父作用域；非 `isFinishing` 的配置变化重建不停止投屏。`MainActivity` 不持有中转代理字段，退出清理由投屏控制器负责。取消父作用域会停止持续收集器与后台任务；播放记录最终保存与设置/播放偏好等一次性用户数据写入须脱离已取消的父 Job 运行至完成，避免退出瞬间丢失最终落盘。

## 纯逻辑与副作用分层

- 状态转移、显隐谓词、展示文案分支放在无 Android 依赖的 `*Logic` / `*Policy` 对象（见 `docs/agents/codebase-map.md`），由 JVM 单测直接覆盖。
- Controller 只做 `Player`/网络/存储/协程副作用，通过构造参数注入作用域、时钟与假实现；构造参数追加在末尾，测试用假体（FakePlayer、ScriptedRelayProxy、InMemoryUserDataStore）。

## 状态建模

- 用封闭类型表达互斥状态，不让子类携带不可能值（例如“非空提示”类型里不包含 `None` 分支再在渲染时 `return`）。
- 同一概念只有一个谓词/辅助函数：新增 `shouldShowPlayerHint` 这类通用谓词时删除或委托旧专用谓词，避免死代码分叉。
- 守卫/异常回退逻辑抽到一处共享（如过滤 fail-open 在 `HlsAdFilter` 内），不在调用方复制同一扫描/捕获形状。

## 命名与一致性

- 同一含义跨层使用同一词：返回开关的 lambda 统一叫 `*Provider`（如 `adFilterEnabledProvider`）；负面命名（`noFilterNote`）改成正向含义（`showNoFilterNote`）。
- 参数、属性重名遮蔽要避免；测试里明确区分被记录的参数与承载字段。
- 注释/KDoc 与代码同改：行为换了，文档里的“来自 X”“只清 cast 提示”等句子必须同步；运行时来源写实际对象（`AdFilterPreference`），不写旧的持久化字段。

## 领域词汇与文案

- 注释、KDoc、工单说明、用户可见文案使用 `GLOSSARY.md` 的术语（广告分片、广告过滤、中转投屏、直投、轻提示胶囊等），不用其 `_Avoid_` 同义词。
- ADR/GLOSSARY 修订后，直接与之矛盾的既有用户文案同步更新（如中转说明补充可过滤播放列表）。
- 所有用户可见文案走 `res/values/strings.xml`；按规格给出的 key 与原文逐字出现，不重复已有 key。

## 图标与播放页资源

- 图标只从既有 Material Symbols 组合库取，在 `PlayerIcons.kt` 的 `PlayerIconKind` / `PlayerIconSlot` 增补并同步 `PlayerIconsTest` 的计数与清单；播放页图标不新建 `res/drawable` 矢量副本。
- 纯图标键提供非空 `contentDescription`；装饰图标显式 `decorative = true`（CD null）。

## 测试

- 纯规则用表驱动 JVM 单测覆盖输入→输出；控制器只断言公开入口后的状态/事件；不联网、不依赖真实时钟、不写仪器测试、不加新测试依赖。
- 修复缺陷时先写能变红的测试；跨票合并后的冲突解决不能丢掉任一侧新增的测试用例。
- media3 解析器/Compose UI 等 Android 依赖层不做 JVM 单测，按编译 + 集成验证；把可测规则抽成纯函数。

## 评审尺度

- 只报告有实际维护/行为影响的问题：与标准或规格冲突、不可达状态、重复实现会分叉、误导性文档/文案。
- 风格纯偏好（个人排版、无行为影响的命名喜好）不报；机械规则交给脚本/工具。
