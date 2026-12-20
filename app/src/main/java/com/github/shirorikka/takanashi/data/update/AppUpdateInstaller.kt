package com.github.shirorikka.takanashi.data.update

/** 拉起安装的结果，供控制器决定下载状态如何迁移。 */
enum class InstallStartResult {
    /** 已用 FileProvider 拉起系统安装器。 */
    StartedInstaller,

    /** 缺少「安装未知来源应用」权限，已跳转对应系统设置页。 */
    OpenedUnknownSourcesSettings,

    /** 已下载的安装包文件不存在（可能被系统清理）。 */
    MissingFile,

    /** 系统未找到可处理安装请求的界面（极少见），拉起失败。 */
    LaunchFailed,
}

/**
 * 拉起系统安装器的接缝：控制器依赖此接口，测试注入替身；
 * 生产实现（`AndroidAppUpdateInstaller`）用 [InstallLaunchPolicy] 判定并用 FileProvider 拉起安装器。
 */
fun interface AppUpdateInstaller {

    /** 尝试安装 [filePath] 对应的已下载安装包。 */
    fun startInstall(filePath: String, versionName: String): InstallStartResult

    companion object {
        /** 默认替身：不执行任何安装动作（测试/未接线场景）。 */
        val NoOp: AppUpdateInstaller = AppUpdateInstaller { _, _ -> InstallStartResult.MissingFile }
    }
}
