# 直投的 DLNA 控制点改用 jUPnP（产品层自建 AVTransport 编排）

直投（ADR-0002）需要一个 DLNA/UPnP **控制点**：用 SSDP 发现局域网内的 **投屏设备**，再把当前 **集** 的 **可播地址** 通过 `AVTransport.SetAVTransportURI` 推给电视。原 ADR-0003 选用的 UPnPCast 实测无法投屏成功，故撤销 ADR-0003：**直投控制点改用 jUPnP 4.0.0 作为协议栈基座，产品层自建 AVTransport 编排**。

撤销 ADR-0003 的三条理由逐条对应如下：

- **失败与「局域网没设备」在 API 上不可区分**：UPnPCast 把 SSDP 套接字绑定失败、组播收包失败、没有响应等所有错误统一压成空设备列表，`discover` 的返回值无法区分「局域网里没有设备」与「发现过程本身出错」，手机端也无法分辨失败发生在发现、下发指令还是电视侧拉流。jUPnP 的 `RegistryListener` 保留设备加入 / 移除与错误语义，发现改为累积设备列表的 Flow，由产品层按窗口收口。
- **发现绑默认网卡 + 1900 端口**：UPnPCast 把发现绑定在默认网卡的 1900 端口上，多网卡或系统组播受限时静默失败。jUPnP 的 Android 配置使用 Android 路由器与网卡工厂，按系统网络状态选择网卡，并在 Wi-Fi / 蜂窝切换时自行执行 disable→enable。
- **唯一发源是 JitPack**：UPnPCast 只在 JitPack 发布，是 `settings.gradle.kts` 里唯一一个非 google/mavenCentral 的仓库，可靠性弱于 Maven Central。改用 jUPnP 4.0.0 后依赖只来自 **Google** 与 **Maven Central**，移除 JitPack 仓库声明与其 `content` 过滤。

产品层自建 AVTransport 编排：投屏对目标设备的 `AVTransport` 服务执行 `SetAVTransportURI`（带 DIDL-Lite 元数据的实例 ID 0、当前 URI 与元数据）再执行 `Play`（Speed=1）；停止执行 `Stop`。两个动作都通过 `org.jupnp.support` 的 AVTransport action 回调包装发起，并封装为调用方可等待的协程结果；任一动作失败或超时，投屏返回 `false`，不留下「半投出」状态。本轮只做发现、推送并开始播放、停止，Pause / Seek / 音量 / GENA 事件订阅不进入本轮。

## Considered Options

- **继续用 UPnPCast**：被否决——三条理由即其无法修复的缺陷（失败不可区分、默认网卡 + 1900 硬绑、唯一发源 JitPack）。
- **mmupnp**：被否决——Java 老库、无协程 API、维护沉寂，且同样需要自己写发现线程与组播锁处理。
- **Cling / 4thline**：被否决——已停止维护，且体积大。
- **自研 SSDP + SOAP 控制点**：被否决——重复造轮子，且这部分正是本项目不打算投入质量成本的部分。
- **在 Activity 内创建并关闭整个 `UpnpService`**：被否决——旋转屏幕重建 Activity 会重置控制点并中断进行中的投屏请求，且启动即持锁让从不投屏的会话也占资源；改由进程级实例按需 enable / idle。

## Consequences

- 依赖：新增 jUPnP 4.0.0 的 Android bundle 与 support 模块（DIDL 模型与 AVTransport action 回调包装不在 Android bundle 的传递依赖里，须显式声明），并新增 SLF4J 运行时实现；移除 UPnPCast 依赖与 JitPack 仓库，依赖只来自 Google 与 Maven Central。jUPnP 4.0.0 字节码为 Java 11、Android 侧要求 API 26+，与本项目编译目标与 minSdk 一致。
- 设备准入：只保留声明了 `AVTransport:1` 服务的设备（含根设备或嵌入设备中暴露该服务的设备），判断放在协议层实现内；删除 `CastDevice.isTv` 猜测字段，同一设备以 UDN 去重，设备离线 / byebye / 过期后从列表消失。
- 协议栈生命周期采用「空闲只 disable router、需要时 enable」：进程内持有一个懒创建的 `UpnpService` 实现实例（Android 配置：Jetty 9.4 传输、Android 路由器与网卡工厂），启停只有 `ensureEnabled()`（路由器未启用则启用，幂等，在 `discover()` 与 `cast()` 入口调用）与 `idle()`（调用路由器 `disable()`，释放 MulticastLock 与高性能 Wi-Fi 锁、停止传输、重置 Jetty 容器）两个动作。不关闭整个 `UpnpService`（registry、线程池、连通性接收器保留，不重建对象图），也不引入引用计数与 `shutdown()` 概念。调用时机全部由 **CastController** 决定：面板关闭且没有已投出电视时（`close()`）与 `stop()` 之后；`MainActivity` 不再创建或关停控制点，旋转屏幕等 Activity 重建不影响进程级实例。路由器在 Wi-Fi / 蜂窝切换时由 jUPnP 自身执行 disable→enable，与上述空闲转换同一条路径。
- `DlnaCastApi` 仍是产品层与协议栈之间的唯一边界：`discover()` 改为返回累积设备列表的 Flow（窗口内设备加入或移除即发射最新列表，窗口结束或上游取消时完成），新增 `idle()`，`cast()` / `stop()` 签名不变。
- Android 路由器会使用 `WIFI_MODE_FULL_HIGH_PERF` 的 WifiLock，manifest 需显式声明 `WAKE_LOCK`（连同既有的 `INTERNET`、`ACCESS_NETWORK_STATE`、`ACCESS_WIFI_STATE`、`CHANGE_WIFI_MULTICAST_STATE`）。
- 本 ADR 撤销 ADR-0003；ADR-0003 文件已删除，追溯见 git 历史。真实协议栈（SSDP 发现、SOAP 请求、AVTransport 编排、jUPnP 生命周期）属集成性质，不做自动化测试，按真机手动验证清单执行。
