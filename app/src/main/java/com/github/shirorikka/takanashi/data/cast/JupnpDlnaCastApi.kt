package com.github.shirorikka.takanashi.data.cast

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import org.jupnp.UpnpService
import org.jupnp.UpnpServiceImpl
import org.jupnp.android.AndroidRouter
import org.jupnp.android.AndroidUpnpServiceConfiguration
import org.jupnp.model.meta.LocalDevice
import org.jupnp.model.meta.RemoteDevice
import org.jupnp.protocol.ProtocolFactory
import org.jupnp.registry.Registry
import org.jupnp.registry.RegistryListener
import org.jupnp.transport.Router

/**
 * [DlnaCastApi] 的生产实现：jUPnP 4.0.0 控制点（Android 配置：Jetty 9.4 传输、
 * Android 路由器与网卡工厂）。
 *
 * 进程内单实例、懒创建：首次发现时才创建并启动 `UpnpService`，从不投屏的会话
 * 不创建协议栈、不占组播锁与 Wi-Fi 锁；Activity 旋转重建不影响它。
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
    private var service: UpnpService? = null

    /** 首次发现时同步创建一次协议栈；创建失败不缓存半成品，下次再试。 */
    private fun upnpService(): UpnpService = synchronized(serviceLock) {
        service ?: createService().also { service = it }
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
     * 收集被取消时完成；初始化或搜索失败时以空列表结束，按"未发现设备"处理。
     */
    override fun discover(timeoutMillis: Long): Flow<List<CastDevice>> = channelFlow {
        val upnpService = try {
            upnpService()
        } catch (cause: Exception) {
            Log.w(TAG, "jUPnP 协议栈初始化失败，按未发现设备处理", cause)
            send(emptyList())
            return@channelFlow
        }
        val registry = upnpService.registry
        if (registry == null) {
            send(emptyList())
            return@channelFlow
        }
        val collector = DiscoveryCollector()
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
            Log.w(TAG, "jUPnP 设备发现失败，按未发现设备处理", cause)
            send(emptyList())
        } finally {
            registry.removeListener(listener)
        }
    }.flowOn(Dispatchers.IO)

    /**
     * AVTransport 推送编排（SetAVTransportURI + Play）由后续票实现；在此之前
     * 安全返回 false，控制器按投屏失败提示用户改选设备。
     */
    override suspend fun cast(device: CastDevice, url: String, title: String?): Boolean = false

    /** AVTransport 停止编排由后续票实现；没有已投出目标时安全返回 true。 */
    override suspend fun stop(): Boolean = true

    companion object {
        private const val TAG = "JupnpDlnaCastApi"

        @Volatile
        private var instance: JupnpDlnaCastApi? = null

        /** 进程内共享的单例：Activity 重建不重置控制点。 */
        fun shared(context: Context): JupnpDlnaCastApi = synchronized(this) {
            instance ?: JupnpDlnaCastApi(context.applicationContext).also { instance = it }
        }
    }
}
