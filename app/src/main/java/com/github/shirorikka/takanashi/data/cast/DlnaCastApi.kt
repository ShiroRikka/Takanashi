package com.github.shirorikka.takanashi.data.cast

import kotlinx.coroutines.flow.Flow

/**
 * 一台局域网内的 **投屏设备**（见 GLOSSARY.md）：通过 SSDP 发现、可接收
 * **投屏** 的电视或播放器。
 *
 * @param id 设备唯一标识（UDN），同一台设备稳定不变，用于在发现列表与
 *   实际投屏之间对应设备。
 * @param name 设备名，如"客厅电视"。
 * @param address 局域网 IP 地址。
 */
data class CastDevice(
    val id: String,
    val name: String,
    val address: String,
)

/**
 * 投屏的领域层与 DLNA 库之间的唯一边界，与 spec 中 `SourceApi` 同样的用意：
 * 上层只认这个接口，真实实现（jUPnP 控制点）是唯一需要手动验证的部分。
 *
 * 调用方负责吞掉实现可能抛出的异常并翻译成用户可见的状态，不要让异常冒到 UI。
 */
interface DlnaCastApi {

    /**
     * 搜索局域网内的投屏设备，返回**累积设备列表的 Flow**。
     *
     * 发现窗口内每次有设备加入或移除都发射最新列表，窗口（[timeoutMillis] 毫秒）
     * 结束或收集被取消时完成；窗口长度由调用方决定。
     *
     * 无设备时以空列表结束；搜索本身失败（组播被系统拒绝等）同样表现为空列表，
     * UI 统一按"未发现设备"引导用户检查局域网。
     */
    fun discover(timeoutMillis: Long): Flow<List<CastDevice>>

    /**
     * 把 [url] 推给 [device] 直接播放（**直投**，见 GLOSSARY.md）。
     *
     * @param title 电视上显示的媒体名；null 表示不指定。
     * @return 设备是否接受该请求；网络异常按 false 处理。
     */
    suspend fun cast(device: CastDevice, url: String, title: String?): Boolean

    /** 停止当前投屏；无投屏时也安全。 */
    suspend fun stop(): Boolean

    /**
     * 释放协议栈资源进入空闲（释放组播锁与 Wi-Fi 锁、停止传输）。
     *
     * 未创建或未启用时安全、幂等；实现内不抛异常（协程取消照常传播）。
     */
    suspend fun idle()
}
