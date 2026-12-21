package com.github.shirorikka.takanashi.ui.cast

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [NotificationPermissionPolicy] 的纯 JVM 测试：按系统版本决定是否申请通知权限。 */
class NotificationPermissionPolicyTest {

    @Test
    fun android12LAndBelowDoesNotRequestNotificationPermission() {
        assertFalse(NotificationPermissionPolicy.shouldRequest(sdkInt = 32))
    }

    @Test
    fun android13RequestsNotificationPermission() {
        assertTrue(NotificationPermissionPolicy.shouldRequest(sdkInt = 33))
    }

    @Test
    fun android17RequestsNotificationPermission() {
        assertTrue(NotificationPermissionPolicy.shouldRequest(sdkInt = 37))
    }
}
