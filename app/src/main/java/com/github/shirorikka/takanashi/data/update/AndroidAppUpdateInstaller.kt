package com.github.shirorikka.takanashi.data.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File

/**
 * 拉起系统安装器的生产实现：用 [InstallLaunchPolicy] 判定动作；
 * 无「安装未知来源应用」权限时跳转 `ACTION_MANAGE_UNKNOWN_APP_SOURCES` 设置页，
 * 否则以 FileProvider content URI + `ACTION_VIEW` 拉起系统安装器。
 *
 * 系统设置页/安装器交互不做自动化测试（薄壳，按真机手动验证）。
 */
class AndroidAppUpdateInstaller(
    context: Context,
) : AppUpdateInstaller {

    private val appContext = context.applicationContext

    override fun startInstall(filePath: String, versionName: String): InstallStartResult {
        val file = File(filePath)
        val sdkInt = Build.VERSION.SDK_INT
        val canRequestPackageInstalls = if (sdkInt >= 26) {
            appContext.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
        return when (
            InstallLaunchPolicy.decide(
                sdkInt = sdkInt,
                canRequestPackageInstalls = canRequestPackageInstalls,
                fileExists = file.exists(),
            )
        ) {
            InstallLaunch.MissingFile -> InstallStartResult.MissingFile
            InstallLaunch.OpenUnknownSourcesSettings -> {
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse(InstallLaunchPolicy.settingsPackageUri(appContext.packageName)),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    appContext.startActivity(intent)
                    InstallStartResult.OpenedUnknownSourcesSettings
                } catch (_: Exception) {
                    InstallStartResult.LaunchFailed
                }
            }
            InstallLaunch.StartInstaller -> {
                val authority = InstallLaunchPolicy.fileProviderAuthority(appContext.packageName)
                val uri = FileProvider.getUriForFile(appContext, authority, file)
                val intent = Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, InstallLaunchPolicy.APK_MIME_TYPE)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    appContext.startActivity(intent)
                    InstallStartResult.StartedInstaller
                } catch (_: Exception) {
                    InstallStartResult.LaunchFailed
                }
            }
        }
    }
}
