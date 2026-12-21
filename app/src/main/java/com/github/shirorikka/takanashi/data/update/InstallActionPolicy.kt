package com.github.shirorikka.takanashi.data.update

/** 拉起系统安装器前的动作判定结果。 */
enum class InstallAction {
    /** 已有「安装未知来源应用」权限，直接拉起安装器。 */
    START_INSTALL,

    /** 缺少「安装未知来源应用」权限，先跳转对应系统设置页。 */
    OPEN_UNKNOWN_SOURCES_SETTINGS,
}

/** 安装动作判定（纯函数）：无「安装未知来源应用」权限时先打开设置页，否则直接安装。 */
object InstallActionPolicy {

    fun decide(canRequestPackageInstalls: Boolean): InstallAction =
        if (!canRequestPackageInstalls) {
            InstallAction.OPEN_UNKNOWN_SOURCES_SETTINGS
        } else {
            InstallAction.START_INSTALL
        }
}
