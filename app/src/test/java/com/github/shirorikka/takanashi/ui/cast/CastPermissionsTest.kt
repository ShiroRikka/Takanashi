package com.github.shirorikka.takanashi.ui.cast

import android.Manifest
import org.junit.Assert.assertEquals
import org.junit.Test

/** [CastPermissions] 的纯 JVM 测试：按系统版本给出投屏发现需要申请的权限。 */
class CastPermissionsTest {

    @Test
    fun android13To16NeedsNearbyWifiDevicesOnly() {
        assertEquals(
            listOf(Manifest.permission.NEARBY_WIFI_DEVICES),
            CastPermissions.required(sdkInt = 36),
        )
    }

    @Test
    fun android17NeedsLocalNetworkPermissionToo() {
        assertEquals(
            listOf(
                Manifest.permission.NEARBY_WIFI_DEVICES,
                Manifest.permission.ACCESS_LOCAL_NETWORK,
            ),
            CastPermissions.required(sdkInt = 37),
        )
    }
}
