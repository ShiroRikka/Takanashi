package com.github.shirorikka.takanashi.data.cast

import org.jupnp.model.meta.DeviceDetails
import org.jupnp.model.meta.RemoteDevice
import org.jupnp.model.meta.RemoteDeviceIdentity
import org.jupnp.model.meta.RemoteService
import org.jupnp.model.types.DeviceType
import org.jupnp.model.types.UDAServiceId
import org.jupnp.model.types.UDAServiceType
import org.jupnp.model.types.UDN
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.URI
import java.net.URL

/**
 * 协议层的设备准入与去重逻辑：只接纳声明了 AVTransport:1 服务的设备（根设备
 * 或嵌入设备），按 UDN 去重；排序由上层状态机负责。不依赖真实网络与 jUPnP 运行时。
 */
class JupnpDeviceMappingTest {

    @Test
    fun rootDeviceWithAVTransportIsAdmitted() {
        val device = remoteDevice(
            udn = "uuid:tv-1",
            friendlyName = "客厅电视",
            location = "http://192.168.1.10:1234/desc.xml",
            services = arrayOf(avTransportService()),
        )

        val mapped = JupnpDeviceMapping.toCastDevice(device)

        assertEquals(
            CastDevice(id = "uuid:tv-1", name = "客厅电视", address = "192.168.1.10"),
            mapped,
        )
    }

    @Test
    fun embeddedDeviceWithAVTransportAdmitsRootDevice() {
        val embedded = remoteDevice(
            udn = "uuid:tv-1-embedded",
            friendlyName = "Renderer",
            services = arrayOf(avTransportService()),
        )
        val root = remoteDevice(
            udn = "uuid:tv-1",
            friendlyName = "客厅电视",
            location = "http://192.168.1.10:1234/desc.xml",
            services = arrayOf(connectionManagerService()),
            embedded = arrayOf(embedded),
        )

        val mapped = JupnpDeviceMapping.toCastDevice(root)

        assertEquals("uuid:tv-1", mapped?.id)
        assertEquals("客厅电视", mapped?.name)
        assertEquals("192.168.1.10", mapped?.address)
    }

    @Test
    fun deviceWithoutAVTransportIsRejected() {
        val router = remoteDevice(
            udn = "uuid:router-1",
            friendlyName = "客厅路由器",
            services = arrayOf(connectionManagerService()),
        )

        assertNull(JupnpDeviceMapping.toCastDevice(router))
    }

    /** 准入看的是 AVTransport 服务而不是设备类型：MediaServer 暴露该服务也应被接纳。 */
    @Test
    fun nonRendererTypeWithAVTransportIsAdmitted() {
        val mediaServer = remoteDevice(
            udn = "uuid:nas-1",
            friendlyName = "客厅 NAS",
            deviceType = DeviceType("schemas-upnp-org", "MediaServer", 1),
            services = arrayOf(avTransportService()),
        )

        val mapped = JupnpDeviceMapping.toCastDevice(mediaServer)

        assertEquals(
            CastDevice(id = "uuid:nas-1", name = "客厅 NAS", address = "192.168.1.10"),
            mapped,
        )
    }

    @Test
    fun friendlyNameFallsBackWhenBlank() {
        val device = remoteDevice(
            udn = "uuid:tv-2",
            friendlyName = " ",
            services = arrayOf(avTransportService()),
        )

        assertEquals("uuid:tv-2", JupnpDeviceMapping.toCastDevice(device)?.name)
    }

    @Test
    fun collectorDedupesByUdnAndKeepsLatestName() {
        val collector = DiscoveryCollector()
        collector.add(
            remoteDevice(
                udn = "uuid:tv-1",
                friendlyName = "旧名字",
                services = arrayOf(avTransportService()),
            ),
        )
        collector.add(
            remoteDevice(
                udn = "uuid:tv-1",
                friendlyName = "新名字",
                services = arrayOf(avTransportService()),
            ),
        )

        assertEquals(listOf("新名字"), collector.snapshot().map { it.name })
    }

    @Test
    fun collectorRemovesOfflineDevice() {
        val collector = DiscoveryCollector()
        val tv = remoteDevice(
            udn = "uuid:tv-1",
            friendlyName = "客厅电视",
            services = arrayOf(avTransportService()),
        )
        collector.add(tv)

        collector.remove(tv)

        assertTrue(collector.snapshot().isEmpty())
    }

    private fun remoteDevice(
        udn: String,
        friendlyName: String,
        location: String = "http://192.168.1.10:1234/desc.xml",
        deviceType: DeviceType = DeviceType("schemas-upnp-org", "MediaRenderer", 1),
        services: Array<RemoteService> = emptyArray(),
        embedded: Array<RemoteDevice> = emptyArray(),
    ): RemoteDevice {
        val identity = RemoteDeviceIdentity(
            UDN.valueOf(udn),
            1800,
            URL(location),
            null,
            InetAddress.getByName("192.168.1.20"),
        )
        return RemoteDevice(
            identity,
            deviceType,
            DeviceDetails(friendlyName),
            services,
            embedded,
        )
    }

    private fun avTransportService(): RemoteService = RemoteService(
        UDAServiceType("AVTransport", 1),
        UDAServiceId("AVTransport"),
        URI("/avt/desc.xml"),
        URI("/avt/control"),
        URI("/avt/event"),
    )

    private fun connectionManagerService(): RemoteService = RemoteService(
        UDAServiceType("ConnectionManager", 1),
        UDAServiceId("ConnectionManager"),
        URI("/cm/desc.xml"),
        URI("/cm/control"),
        URI("/cm/event"),
    )
}
