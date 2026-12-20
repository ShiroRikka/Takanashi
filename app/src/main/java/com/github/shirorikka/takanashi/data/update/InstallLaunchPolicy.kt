package com.github.shirorikka.takanashi.data.update

/** 拉起安装的最终动作。 */
enum class InstallLaunch {
    /** 用 FileProvider content URI 拉起系统安装器。 */
    StartInstaller,

    /** 缺少「安装未知来源应用」权限，先跳转对应系统设置页。 */
    OpenUnknownSourcesSettings,

    /** 已下载的安装包文件不存在（可能被清理），提示重新下载。 */
    MissingFile,
}

/**
 * 安装拉起判定（纯函数）：在 [InstallActionPolicy] 的权限判定之上补充已下载文件存在性检查。
 */
object InstallLaunchPolicy {

    const val APK_MIME_TYPE = "application/vnd.android.package-archive"

    fun decide(
        sdkInt: Int,
        canRequestPackageInstalls: Boolean,
        fileExists: Boolean,
    ): InstallLaunch {
        if (!fileExists) return InstallLaunch.MissingFile
        return when (InstallActionPolicy.decide(sdkInt, canRequestPackageInstalls)) {
            InstallAction.OPEN_UNKNOWN_SOURCES_SETTINGS -> InstallLaunch.OpenUnknownSourcesSettings
            InstallAction.START_INSTALL -> InstallLaunch.StartInstaller
        }
    }

    /** FileProvider authority：`${applicationId}.fileprovider`（与 manifest 中声明一致）。 */
    fun fileProviderAuthority(applicationId: String): String = "$applicationId.fileprovider"

    /** `ACTION_MANAGE_UNKNOWN_APP_SOURCES` 设置页的 package Uri 字符串。 */
    fun settingsPackageUri(applicationId: String): String = "package:$applicationId"
}
