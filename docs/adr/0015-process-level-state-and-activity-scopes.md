# 进程级状态归 Application，页面控制器使用 Activity 可取消作用域

Activity 因主题、字体、语言等配置变化重建或退出后重新打开时，`onCreate` 会重建页面与功能控制器。此前用户数据存储、规则存储、广告过滤全局开关、投屏控制器与播放控制器都在 `MainActivity` 中构造，且部分控制器的收集器挂在不会取消的作用域上：重建后会出现多份用户数据存储实例与独立写锁、广告过滤开关短暂回跳、旧播放控制器继续收集事件、搜索/详情/测速等后台任务残留；退出应用时也只停止中转代理，没有统一停止直投、释放 DLNA 控制点并复位投屏状态。

本次决定把**进程级状态**与**页面级控制器生命周期**分成两层：进程级共享状态由 `TakanashiApplication` 持有并在进程启动时初始化一次；页面/功能控制器仍按 Activity 生命周期创建，但由 `MainActivity` 用同一个可取消的父协程作用域统一托管，Activity 销毁时统一取消；退出应用（`isFinishing`）时先通过进程级投屏控制器停止投屏与代理，再取消 Activity 父作用域。

## 决定

1. **进程级状态归 `TakanashiApplication`**：唯一的 `UserDataStore`、唯一的 `RuleStore`、广告过滤单一真源 `AdFilterPreference`（及其进程作用域）、进程级 `CastController`（装配进程级 DLNA 控制点与 `LocalRelayProxy` 单例）和进程级 `AppUpdateController` 均由 `TakanashiApplication` 创建并持有，生命周期与进程一致。`AdFilterPreference.start()` 与中转代理的广告过滤开关 provider 只在应用启动时执行/接线一次；`MainActivity` 只从 Application 取用这些依赖，不再自行构造或重设它们。
2. **页面控制器显式接受 Activity 父作用域派生的作用域**：`MainActivity.onCreate()` 创建一个父 `SupervisorJob`，从它派生后台调度器作用域（`Dispatchers.Default`）与主线程调度器作用域（`Dispatchers.Main.immediate`），并把对应作用域显式注入本次 Activity 创建的控制器：搜索、规则管理、规则仓库、引导、收藏、播放历史、继续观看、详情等继续使用后台作用域；播放控制器、设置控制器等需要主线程回调的继续使用主线程作用域。各控制器原有的线程语义保持不变，不把所有任务统一挪到主线程。
3. **Activity 销毁统一取消父作用域**：`MainActivity.onDestroy()` 取消本次 Activity 的父作用域，使旧的播放控制器收集器（广告过滤开关同步、投屏广告过滤事件）、搜索、详情加载、线路测速等后台任务全部停止。不新增每个控制器的 `close()` 接口，也不新增仅包装作用域取消的浅模块；控制器构造参数注入的 `CoroutineScope` 已足够作为唯一测试接缝。**一次性用户数据写入是例外**：`onDestroy()` 可能早于 Compose `DisposableEffect.onDispose` 触发播放控制器 `release()`，因此播放记录最终保存（含已在途的周期保存）与设置/播放偏好等一次性持久化写入脱离已取消的父 Job 运行至完成，不因作用域取消而跳过或被半途取消；持续收集器与后台任务仍随父作用域取消停止，不留下长期运行的任务。
4. **退出应用与重建清理顺序**：`MainActivity.onDestroy()` 在 `isFinishing` 为真时，**先**调用进程级 `CastController.stop()`（取消设备发现与在途投屏任务并清空引用、清空面板/设备列表/发现中/提示等瞬态投屏 UI 状态与已投出状态、停止中转代理、通知电视停止、随后释放协议栈进入空闲；保留用户选过的投屏方式与当前媒体），**再**取消 Activity 父作用域；`CastController` 运行在 Application 的进程级作用域上，因此随后取消 Activity 作用域不会打断停止流程，一次性用户数据写入也可继续完成。非 `isFinishing` 的配置变化重建不停止投屏，仅取消旧 Activity 的父作用域。`MainActivity` 不再持有中转代理字段，退出清理由投屏控制器负责。

## Considered Options

- **仅把 `UserDataStore` 与 `AdFilterPreference` 挪进 Application**：被否决——投屏控制器仍随 Activity 重建，重建时无法保留正在进行的投屏与投屏 chip；旧播放控制器的收集器与搜索/详情/测速后台任务仍残留；退出应用仍只停中转代理，不能统一停止直投、释放控制点并复位状态。
- **把全部页面/功能控制器也搬进 Application**：被否决——页面控制器持有当前导航/播放/详情等页面会话状态，Activity 销毁后没有自然的取消点，旧页面状态与收集器会跨 Activity 泄漏；Application 只应持有与进程同生命周期的状态，页面级状态仍应跟随 Activity 生命周期。
- **为每个控制器增加 `close()` 或只包装作用域取消的浅模块/持有者**：被否决——每个控制器已通过构造参数显式接受 `CoroutineScope`，统一取消父作用域即可停止所有协程任务；逐控制器 `close()` 会带来重复样板与漏调风险，仅包装 `SupervisorJob` 取消的类没有独立行为也未减少调用方复杂度，不值得作为新测试接缝。
- **`isFinishing` 时只停止中转代理（原行为）**：被否决——直投与中转投屏的完整收尾需要统一入口；由进程级 `CastController.stop()` 负责代理、控制点与状态复位，可保证退出后电视停止播放、控制点释放且重新打开无残留投屏状态或轻提示。
- **引入依赖注入框架管理作用域与进程级状态**：超出本应用当前需要，且会引入额外构建与学习成本；保持构造参数显式注入即可。

## Consequences

- **与既有 ADR 的衔接与显式取代**：延续 ADR-0008 的决定——DLNA 控制点仍是进程级单例、不随 Activity 重建创建或关停，启停与空闲仍由 `CastController` 决定；本 ADR 进一步明确 `CastController` 由 `TakanashiApplication` 持有并保留投屏控制状态，退出应用时经其 `stop()`（取消发现、复位投屏状态、停止中转代理、通知电视停止并停止控制点进入空闲）触发收尾。直投与中转投屏的边界仍按 ADR-0002 保持不变（中转代理与前台服务仍是进程级单例，旋转/重建不中断电视上的中转流），但**本 ADR 显式取代 ADR-0002 中「投屏控制状态仍随 Activity 重置」一句**：投屏控制器改为进程级后，投屏状态与进行中的投屏跨 Activity 重建保留；退出应用时的收尾也不再只有停止代理与前台服务，而是同时通知电视停止、停止 DLNA 控制点并复位投屏状态。按 `docs/agents/domain.md` 的冲突暴露要求在此明确记录取代关系；遵照 #152 不重写 ADR-0002/ADR-0008 原文（既有 ADR 文件保持原样），以本 ADR 记录冲突条款的取代。`TakanashiApplication` 持有进程级控制器的做法沿用 ADR-0009 中 `AppUpdateController` 的先例，并扩展到投屏、用户数据、规则存储与广告过滤开关。
- `MainActivity` 不再创建或重设进程级状态，也不再持有中转代理字段；页面/功能控制器的构造位置仍在 `MainActivity`，但作用域来自同一个 Activity 父 `SupervisorJob`。
- 广告过滤单一真源继续显式注入 `SettingsController`、`PlayerController` 与中转代理 provider，控制器构造函数不隐式新建私有实例。
- 不修改 `GLOSSARY.md`；原有投屏方式与控制点 ADR 文件不重写，但 ADR-0002 中与本决定冲突的「投屏控制状态仍随 Activity 重置」条款已在上文显式标注取代（按 `docs/agents/domain.md` 暴露冲突，不做静默覆盖）。现有 JVM 单测作为回归网保持通过；Application/Activity 组合根接线与退出清理按人工验证清单核对（Activity 重建后投屏与开关保持、Activity 销毁后无残留收集器与后台任务、退出应用后电视停止播放/代理停止/控制点释放、重新打开无残留投屏状态或面板/设备/轻提示、最后播放记录与设置落盘不丢失），不新增依赖真实 Android 生命周期的 JVM 单测或仪器测试。
- 退出瞬间一次性用户数据写入可在 Activity 父作用域取消后短暂继续直至完成（不保留持续收集器或后台任务）；投屏 `stop()` 复位面板、设备列表、发现中状态与轻提示，重新打开应用不会看到残留投屏 UI 状态。
