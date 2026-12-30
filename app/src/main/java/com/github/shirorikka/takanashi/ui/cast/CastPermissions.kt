package com.github.shirorikka.takanashi.ui.cast

import android.Manifest
import android.os.Build

/**
 * 投屏发现所需的「附近的设备」运行时权限（同一权限组，系统只弹一次授权框）。
 *
 * - Android 13+（targetSdk 33+）：jUPnP 的 AndroidRouter 获取
 *   `WifiManager.MulticastLock` 等 Wi-Fi API 需要 `NEARBY_WIFI_DEVICES`；
 * - Android 17+（API 37，targetSdk 37）：本地网络保护要求
 *   `ACCESS_LOCAL_NETWORK` 才能收发局域网 SSDP 组播与连接投屏设备。
 */
object CastPermissions {

    /** 当前系统版本上投屏发现需要申请的权限（按固定顺序，便于测试与去重）。 */
    fun required(sdkInt: Int = Build.VERSION.SDK_INT): List<String> = buildList {
        if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }
        if (sdkInt >= Build.VERSION_CODES.CINNAMON_BUN) {
            add(Manifest.permission.ACCESS_LOCAL_NETWORK)
        }
    }
}
