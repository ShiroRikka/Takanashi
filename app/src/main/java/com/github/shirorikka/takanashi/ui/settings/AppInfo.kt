package com.github.shirorikka.takanashi.ui.settings

import android.content.Context

/** “关于”区块展示的应用信息。 */
data class AppInfo(
    val name: String,
    val versionName: String,
    val versionCode: Long,
)

/**
 * 从 PackageManager 读取应用名与版本号（不依赖 BuildConfig）。
 * 读取失败时回退到包名与空版本，不让“关于”区块导致崩溃。
 */
fun loadAppInfo(context: Context): AppInfo = try {
    val packageManager = context.packageManager
    val packageInfo = packageManager.getPackageInfo(context.packageName, 0)
    AppInfo(
        name = context.applicationInfo.loadLabel(packageManager).toString()
            .takeIf { it.isNotBlank() }
            ?: context.packageName,
        versionName = packageInfo.versionName.orEmpty(),
        versionCode = packageInfo.longVersionCode,
    )
} catch (cause: Exception) {
    AppInfo(name = context.packageName, versionName = "", versionCode = 0L)
}
