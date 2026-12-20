package com.github.shirorikka.takanashi.data.cast

/**
 * 一台局域网内的 **投屏设备**（见 GLOSSARY.md）：通过 SSDP 发现、可接收
 * **投屏** 的电视或播放器（DLNA 渲染器）。
 *
 * @param id 设备唯一标识（UDN），同一台设备稳定不变，用于在发现列表与
 *   实际投屏之间对应设备。
 * @param name 设备名，如"客厅电视"。
 * @param address 局域网 IP 地址。
 * @param isTv 设备是否像电视/渲染器（可用于 UI 排序，把电视排在前面）。
 */
data class CastDevice(
    val id: String,
    val name: String,
    val address: String,
    val isTv: Boolean,
)

/**
 * 投屏的领域层与 DLNA 库之间的唯一边界，与 spec 中 `SourceApi` 同样的用意：
 * 上层只认这个接口，真实实现（jUPnP 控制点）是唯一需要手动验证的部分。
 *
 * 调用方负责吞掉实现可能抛出的异常并翻译成用户可见的状态，不要让异常冒到 UI。
 */
interface DlnaCastApi {

    /**
     * 搜索局域网内的投屏设备，最多等待 [timeoutMillis] 毫秒。
     *
     * 无设备返回空列表；搜索本身失败（组播被系统拒绝等）在库层面同样表现为
     * 空列表，无法区分，UI 统一按"未发现设备"引导用户检查局域网。
     */
    suspend fun discover(timeoutMillis: Long): List<CastDevice>

    /**
     * 把 [url] 推给 [device] 直接播放（**直投**，见 GLOSSARY.md）。
     *
     * @param title 电视上显示的媒体名；null 表示不指定。
     * @return 设备是否接受该请求；网络异常按 false 处理。
     */
    suspend fun cast(device: CastDevice, url: String, title: String?): Boolean

    /** 停止当前投屏；无投屏时也安全。 */
    suspend fun stop(): Boolean
}
