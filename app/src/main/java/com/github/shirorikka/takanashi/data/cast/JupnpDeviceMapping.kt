package com.github.shirorikka.takanashi.data.cast

import org.jupnp.model.meta.RemoteDevice
import org.jupnp.model.types.UDAServiceType

/**
 * jUPnP 设备模型到领域 [CastDevice] 的准入与映射（纯数据转换，可在 JVM 单测）。
 *
 * 只接纳暴露 `AVTransport:1` 服务的设备（根设备或任一嵌入设备）：路由器、音箱
 * 等不接受投屏的设备不进入列表，避免用户点到必然失败的条目。
 */
internal object JupnpDeviceMapping {

    /** 设备准入与 AVTransport 编排共用的服务类型。 */
    internal val AV_TRANSPORT = UDAServiceType("AVTransport", 1)

    /**
     * @return 可接收投屏的设备；未暴露 AVTransport 服务时返回 null。
     */
    fun toCastDevice(device: RemoteDevice): CastDevice? {
        if (device.findServices(AV_TRANSPORT).isEmpty()) return null
        val udn = device.identity.udn.toString()
        val name = device.details?.friendlyName?.takeIf { it.isNotBlank() } ?: udn
        val address = device.identity.descriptorURL?.host.orEmpty()
        return CastDevice(id = udn, name = name, address = address)
    }
}

/**
 * 发现窗口内累积已发现设备的线程安全容器：jUPnP 的 [org.jupnp.registry.RegistryListener]
 * 回调在协议栈自己的线程上触发，这里按 UDN 去重并维护最新状态。
 */
internal class DiscoveryCollector {

    private val lock = Any()
    private val devices = LinkedHashMap<String, CastDevice>()

    fun add(device: RemoteDevice) {
        val mapped = JupnpDeviceMapping.toCastDevice(device) ?: return
        synchronized(lock) {
            devices[mapped.id] = mapped
        }
    }

    fun remove(device: RemoteDevice) {
        val id = device.identity.udn.toString()
        synchronized(lock) {
            devices.remove(id)
        }
    }

    /** 当前累积的设备快照（按 UDN 去重；排序由上层状态机负责）。 */
    fun snapshot(): List<CastDevice> = synchronized(lock) {
        devices.values.toList()
    }
}
