package com.github.shirorikka.takanashi.data.cast

import org.jupnp.model.meta.RemoteDevice
import org.jupnp.model.types.UDAServiceType

/**
 * jUPnP 设备模型到领域 [CastDevice] 的准入与映射（纯数据转换，可在 JVM 单测）。
 *
 * 只接纳暴露 `AVTransport:1` 服务的设备（根设备或任一嵌入设备）：路由器、音箱
 * 等非渲染器设备不进入列表，避免用户点到必然失败的条目。
 */
internal object JupnpDeviceMapping {

    private val AV_TRANSPORT = UDAServiceType("AVTransport", 1)

    /**
     * @return 可接收投屏的设备；未暴露 AVTransport 服务时返回 null。
     */
    fun toCastDevice(device: RemoteDevice): CastDevice? {
        if (device.findServices(AV_TRANSPORT).isEmpty()) return null
        val udn = device.identity.udn.toString()
        val name = device.details?.friendlyName?.takeIf { it.isNotBlank() } ?: udn
        val address = device.identity.descriptorURL?.host.orEmpty()
        // isTv 是旧接口的猜测字段，设备准入已由 AVTransport 判定，暂统一返回 true；
        // 删除该字段由后续票负责。
        return CastDevice(id = udn, name = name, address = address, isTv = true)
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

    /** 稳定排序快照：电视优先，其次按设备名与 UDN，避免每次发现顺序抖动。 */
    fun snapshot(): List<CastDevice> = synchronized(lock) {
        devices.values.sortedWith(DEVICE_ORDER)
    }

    private companion object {
        val DEVICE_ORDER: Comparator<CastDevice> =
            compareByDescending<CastDevice> { it.isTv }.thenBy { it.name }.thenBy { it.id }
    }
}
