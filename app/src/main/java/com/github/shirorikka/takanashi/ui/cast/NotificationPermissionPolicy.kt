package com.github.shirorikka.takanashi.ui.cast

import android.os.Build

/**
 * 通知权限的版本策略：Android 13+（API 33，`POST_NOTIFICATIONS` 引入）才需要
 * 在运行时申请；Android 12 / 12L 及以下没有该运行时权限，通知默认可见，无需请求。
 */
object NotificationPermissionPolicy {

    /** 当前系统版本是否需要申请通知权限。 */
    fun shouldRequest(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
        sdkInt >= Build.VERSION_CODES.TIRAMISU
}
