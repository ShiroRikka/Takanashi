package com.github.shirorikka.takanashi.data.cast

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jupnp.UpnpService
import org.jupnp.UpnpServiceImpl
import org.jupnp.android.AndroidRouter
import org.jupnp.android.AndroidUpnpServiceConfiguration
import org.jupnp.controlpoint.ActionCallback
import org.jupnp.controlpoint.ControlPoint
import org.jupnp.model.action.ActionInvocation
import org.jupnp.model.message.UpnpResponse
import org.jupnp.model.meta.LocalDevice
import org.jupnp.model.meta.RemoteDevice
import org.jupnp.model.types.UDN
import org.jupnp.protocol.ProtocolFactory
import org.jupnp.registry.Registry
import org.jupnp.registry.RegistryListener
import org.jupnp.support.avtransport.callback.Play
import org.jupnp.support.avtransport.callback.SetAVTransportURI
import org.jupnp.support.avtransport.callback.Stop
import org.jupnp.transport.Router

/**
 * [DlnaCastApi] 的生产实现：jUPnP 4.0.0 控制点（Android 配置：Jetty 9.4 传输、
 * Android 路由器与网卡工厂）。
 *
 * 进程内单实例、懒创建：首次需要（发现或投屏）时才创建并启动 `UpnpService`，
 * 从不投屏的会话不创建协议栈、不占组播锁与 Wi-Fi 锁；Activity 旋转重建不影响它。
 *
 * 协议栈生命周期只有两个显式动作（走 jUPnP 在网络切换时自己已在跑的同一对
 * 转换，不关闭整栈、不重建对象图）：
 * - [ensureEnabled]：路由器未启用则启用（幂等），在 [discover] 与 [cast] 入口调用；
 * - [idle]：调用路由器 `disable()` 释放组播锁与 Wi-Fi 锁、停止传输、重置 Jetty
 *   容器，保留 registry、线程池与连通性接收器；下次需要时 [ensureEnabled]
 *   在同一实例上重新启用路由器。
 *
 * 发现只保留暴露 `AVTransport:1` 服务的设备（根设备或嵌入设备），按 UDN 去重。
 * 这一层是 spec Testing Decisions 里明确不做自动化测试的集成部分：SSDP 与 SOAP
 * 收发只走真机手动验证。
 *
 * 注意：直投把采集站地址原样交给电视，电视侧可能因防盗链 403 而拉不到流；
 * 这是 GLOSSARY.md「直投」定义的固有代价，不是本层可以修复的问题。
 */
class JupnpDlnaCastApi private constructor(context: Context) : DlnaCastApi {

    private val appContext: Context = context.applicationContext
    private val serviceLock = Any()
    @Volatile
    private var service: UpnpService? = null

    /** 串行化路由器 enable/disable 转换，避免并发的 ensureEnabled/idle 交错。 */
    private val routerLock = Any()

    /** 最近一次投屏成功的目标设备 UDN；[stop] 据此向同一台电视发 Stop。 */
    private val targetLock = Any()
    private var castTargetUdn: UDN? = null

    /** 首次需要时同步创建一次协议栈；创建失败不缓存半成品，下次再试。 */
    private fun upnpService(): UpnpService = synchronized(serviceLock) {
        service ?: createService().also { service = it }
    }

    /**
     * 确保协议栈已创建且路由器已启用（幂等）：首次使用时懒创建并启动
     * `UpnpService`（`startup()` 内部会启用路由器），之后若 [idle] 曾禁用
     * 路由器，则在同一实例上调用 `router.enable()` 恢复。
     *
     * 必须在 IO 线程调用（`enable()` 会启动传输并获取组播锁与 Wi-Fi 锁，可能阻塞）。
     * 初始化或启用失败时返回 null，由调用方按未发现设备/投屏失败处理。
     *
     * 若 `startup()` 刚结束、路由器未启用（例如启动过程中网络断开），这里会尝试
     * 启用；仍失败则按不可用处理，不缓存半成品。
     */
    private fun ensureEnabled(): UpnpService? {
        val upnpService = try {
            upnpService()
        } catch (cause: Exception) {
            Log.w(TAG, "jUPnP 协议栈初始化失败", cause)
            return null
        }
        val router = upnpService.router ?: run {
            Log.w(TAG, "jUPnP 路由器不可用")
            return null
        }
        synchronized(routerLock) {
            return try {
                if (router.isEnabled) {
                    upnpService
                } else {
                    router.enable()
                    upnpService
                }
            } catch (cause: Exception) {
                Log.w(TAG, "jUPnP 路由器启用失败", cause)
                null
            }
        }
    }

    private fun createService(): UpnpService {
        val configuration = AndroidUpnpServiceConfiguration()
        val created = object : UpnpServiceImpl(configuration) {
            override fun createRouter(protocolFactory: ProtocolFactory, registry: Registry): Router =
                AndroidRouter(configuration, protocolFactory, appContext)

            /** 启动中途失败时释放已创建的路由器（注销连通性广播接收器）与配置线程池。 */
            fun cleanupAfterStartupFailure() {
                try {
                    router?.shutdown()
                } catch (_: Exception) {
                    // 清理失败不影响失败语义
                }
                try {
                    configuration.shutdown()
                } catch (_: Exception) {
                    // 清理失败不影响失败语义
                }
            }
        }
        return try {
            created.startup()
            created
        } catch (cause: Exception) {
            created.cleanupAfterStartupFailure()
            throw cause
        }
    }

    /**
     * 发现窗口内每次设备加入或移除都发射最新累积列表，[timeoutMillis] 到期或
     * 收集被取消时完成；初始化或搜索失败时：尚未发射过则发空列表结束（按
     * "未发现设备"处理），已发射过则保留已发现的设备不再覆盖。
     */
    override fun discover(timeoutMillis: Long): Flow<List<CastDevice>> = channelFlow {
        val upnpService = ensureEnabled() ?: run {
            Log.w(TAG, "jUPnP 协议栈不可用，按未发现设备处理")
            send(emptyList())
            return@channelFlow
        }
        val registry = upnpService.registry
        if (registry == null) {
            send(emptyList())
            return@channelFlow
        }
        val collector = DiscoveryCollector()
        var emitted = false
        /** 回调在 jUPnP 线程上触发；非阻塞投递，合并积压时只保留最新快照。 */
        fun offerSnapshot() {
            trySend(collector.snapshot())
        }
        val listener = object : RegistryListener {
            override fun remoteDeviceAdded(registry: Registry, device: RemoteDevice) {
                collector.add(device)
                offerSnapshot()
            }

            override fun remoteDeviceUpdated(registry: Registry, device: RemoteDevice) {
                collector.add(device)
                offerSnapshot()
            }

            override fun remoteDeviceRemoved(registry: Registry, device: RemoteDevice) {
                collector.remove(device)
                offerSnapshot()
            }

            override fun remoteDeviceDiscoveryStarted(registry: Registry, device: RemoteDevice) = Unit

            override fun remoteDeviceDiscoveryFailed(
                registry: Registry,
                device: RemoteDevice,
                exception: Exception,
            ) = Unit

            override fun localDeviceAdded(registry: Registry, device: LocalDevice) = Unit

            override fun localDeviceRemoved(registry: Registry, device: LocalDevice) = Unit

            override fun beforeShutdown(registry: Registry) = Unit

            override fun afterShutdown() = Unit
        }
        registry.addListener(listener)
        try {
            // 上一个发现窗口已注册、仍在线的设备不会再次触发 added：先补收当前快照
            registry.remoteDevices.forEach(collector::add)
            send(collector.snapshot())
            emitted = true
            upnpService.controlPoint.search()
            launch {
                delay(timeoutMillis)
                close()
            }
            // 挂起直到窗口到期（close）或收集被取消；之后由 finally 移除监听
            awaitClose()
        } catch (cause: CancellationException) {
            throw cause
        } catch (cause: Exception) {
            Log.w(TAG, "jUPnP 设备发现失败", cause)
            // 尚未发射过才补空列表（按未发现设备）；已列出的设备保留，不因后续失败清空
            if (!emitted) send(emptyList())
        } finally {
            registry.removeListener(listener)
        }
    }.flowOn(Dispatchers.IO)

    /**
     * AVTransport 推送：对目标设备的 AVTransport 服务依次执行 `SetAVTransportURI`
     * （InstanceID=0、当前 URI、DIDL-Lite 元数据）与 `Play`（Speed=1）。
     *
     * 设备不在已发现列表（离线/未知）、未暴露 AVTransport 服务、任一动作失败或
     * 超时都返回 false 且不记住目标（不留「半投出」状态）；只有两个动作都成功
     * 才记住目标供 [stop] 使用。异常一律翻译为 false，协程取消照常传播。
     */
    override suspend fun cast(device: CastDevice, url: String, title: String?): Boolean =
        withContext(Dispatchers.IO) {
            val upnpService = ensureEnabled() ?: run {
                Log.w(TAG, "jUPnP 协议栈不可用，投屏按失败处理")
                return@withContext false
            }
            val registry = upnpService.registry ?: return@withContext false
            val controlPoint = upnpService.controlPoint ?: return@withContext false
            val udn = try {
                UDN.valueOf(device.id)
            } catch (cause: Exception) {
                Log.w(TAG, "投屏目标 UDN 无效：${device.id}", cause)
                return@withContext false
            }
            val remoteDevice = registry.getRemoteDevice(udn, false) ?: run {
                Log.w(TAG, "投屏目标不在已发现列表中：${device.id}")
                return@withContext false
            }
            val avTransport = remoteDevice.findService(JupnpDeviceMapping.AV_TRANSPORT) ?: run {
                Log.w(TAG, "投屏目标未暴露 AVTransport 服务：${device.id}")
                return@withContext false
            }
            val metadata = try {
                AvTransportMetadata.didl(title, url)
            } catch (cause: Exception) {
                Log.w(TAG, "DIDL-Lite 元数据生成失败", cause)
                return@withContext false
            }
            val uriAccepted = executeAvTransportAction(controlPoint) { complete ->
                object : SetAVTransportURI(avTransport, url, metadata) {
                    override fun success(invocation: ActionInvocation<*>) {
                        complete(true)
                    }

                    override fun failure(
                        invocation: ActionInvocation<*>,
                        operation: UpnpResponse?,
                        defaultMsg: String?,
                    ) {
                        Log.w(TAG, "SetAVTransportURI 失败：$defaultMsg")
                        complete(false)
                    }
                }
            }
            if (!uriAccepted) return@withContext false
            val playing = executeAvTransportAction(controlPoint) { complete ->
                object : Play(avTransport, PLAY_SPEED) {
                    override fun success(invocation: ActionInvocation<*>) {
                        complete(true)
                    }

                    override fun failure(
                        invocation: ActionInvocation<*>,
                        operation: UpnpResponse?,
                        defaultMsg: String?,
                    ) {
                        Log.w(TAG, "Play 失败：$defaultMsg")
                        complete(false)
                    }
                }
            }
            if (!playing) return@withContext false
            // 两个动作都成功才记住目标：失败不留「半投出」目标，也不覆盖旧目标
            synchronized(targetLock) { castTargetUdn = udn }
            true
        }

    /**
     * 向最近一次投屏成功的同一台电视发 `Stop`（InstanceID=0）。
     *
     * 没有已投出目标、协议栈不可用、设备已离线或未找到 AVTransport 服务时
     * 安全返回（不抛异常）；无论停止动作成功与否都清掉记住的目标。
     */
    override suspend fun stop(): Boolean = withContext(Dispatchers.IO) {
        val udn = synchronized(targetLock) {
            val target = castTargetUdn
            castTargetUdn = null
            target
        } ?: return@withContext true
        val upnpService = try {
            upnpService()
        } catch (cause: Exception) {
            Log.w(TAG, "jUPnP 协议栈初始化失败，停止投屏按失败处理", cause)
            return@withContext false
        }
        val registry = upnpService.registry ?: return@withContext false
        val controlPoint = upnpService.controlPoint ?: return@withContext false
        val remoteDevice = registry.getRemoteDevice(udn, false) ?: run {
            Log.w(TAG, "停止投屏：目标设备已离线或不在列表中：$udn")
            return@withContext true
        }
        val avTransport = remoteDevice.findService(JupnpDeviceMapping.AV_TRANSPORT) ?: run {
            Log.w(TAG, "停止投屏：目标设备未暴露 AVTransport 服务：$udn")
            return@withContext true
        }
        executeAvTransportAction(controlPoint) { complete ->
            object : Stop(avTransport) {
                override fun success(invocation: ActionInvocation<*>) {
                    complete(true)
                }

                override fun failure(
                    invocation: ActionInvocation<*>,
                    operation: UpnpResponse?,
                    defaultMsg: String?,
                ) {
                    Log.w(TAG, "Stop 失败：$defaultMsg")
                    complete(false)
                }
            }
        }
    }

    /**
     * 释放协议栈资源进入空闲：调用路由器 `disable()`（释放组播锁与 Wi-Fi 锁、
     * 停止传输、重置 Jetty 容器），不关闭整个 `UpnpService`（registry、线程池、
     * 连通性接收器保留，不重建对象图）。
     *
     * 未创建或路由器未启用时安全、幂等返回；任何异常只记日志，不向调用方抛出
     * （协程取消照常传播）。
     *
     * 不调用 `UpnpService.shutdown()` / `configuration.shutdown()`：registry、线程池、
     * 连通性接收器保留，同一实例在下次 [ensureEnabled] 时重新启用路由器。
     */
    override suspend fun idle() = withContext(Dispatchers.IO) {
        val upnpService = service ?: return@withContext
        val router = upnpService.router ?: return@withContext
        try {
            synchronized(routerLock) {
                if (router.isEnabled) router.disable()
            }
        } catch (cause: CancellationException) {
            throw cause
        } catch (cause: Exception) {
            Log.w(TAG, "jUPnP 路由器进入空闲失败", cause)
        }
    }

    /**
     * 发起一个 AVTransport action 回调并等待其成功/失败结果，超时按失败处理。
     *
     * 回调在 jUPnP 自己的同步协议执行器线程上触发；这里用 [CompletableDeferred]
     * 桥接到协程（重复完成是安全的空操作）。超时或外层取消都只影响等待方，
     * 底层 SOAP 请求由 jUPnP 自己的 HTTP 超时收尾。
     */
    private suspend fun executeAvTransportAction(
        controlPoint: ControlPoint,
        start: (complete: (Boolean) -> Unit) -> ActionCallback,
    ): Boolean {
        val result = CompletableDeferred<Boolean>()
        return try {
            withTimeoutOrNull(ACTION_TIMEOUT_MILLIS) {
                val callback = start { accepted -> result.complete(accepted) }
                controlPoint.execute(callback)
                result.await()
            } ?: false
        } catch (cause: CancellationException) {
            throw cause
        } catch (cause: Exception) {
            Log.w(TAG, "AVTransport 动作发起失败", cause)
            false
        }
    }

    companion object {
        private const val TAG = "JupnpDlnaCastApi"

        /** 电视端 `Play` 的 Speed 参数。 */
        private const val PLAY_SPEED = "1"

        /**
         * 单个 AVTransport 动作的等待上限：jUPnP 的 HTTP 客户端默认读超时是 10 秒，
         * 取 8 秒让失败在底层 socket 超时前尽快回到 UI，同时给慢电视留足响应时间。
         */
        private const val ACTION_TIMEOUT_MILLIS = 8_000L

        @Volatile
        private var instance: JupnpDlnaCastApi? = null

        /** 进程内共享的单例：Activity 重建不重置控制点。 */
        fun shared(context: Context): JupnpDlnaCastApi = synchronized(this) {
            instance ?: JupnpDlnaCastApi(context.applicationContext).also { instance = it }
        }
    }
}
