package com.github.shirorikka.takanashi.data.update

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [InstallLaunchPolicy] 纯函数测试：安装文件存在性与「安装未知来源应用」权限共同决定
 * 拉起系统安装器、跳转设置页还是提示文件缺失。
 */
class InstallLaunchPolicyTest {

    @Test
    fun missingApkFileAlwaysReportsMissingFile() {
        assertEquals(
            InstallLaunch.MissingFile,
            InstallLaunchPolicy.decide(sdkInt = 35, canRequestPackageInstalls = true, fileExists = false),
        )
        assertEquals(
            InstallLaunch.MissingFile,
            InstallLaunchPolicy.decide(sdkInt = 35, canRequestPackageInstalls = false, fileExists = false),
        )
    }

    @Test
    fun existingFileWithoutUnknownSourcesPermissionOpensSettings() {
        assertEquals(
            InstallLaunch.OpenUnknownSourcesSettings,
            InstallLaunchPolicy.decide(sdkInt = 35, canRequestPackageInstalls = false, fileExists = true),
        )
        assertEquals(
            InstallLaunch.OpenUnknownSourcesSettings,
            InstallLaunchPolicy.decide(sdkInt = 26, canRequestPackageInstalls = false, fileExists = true),
        )
    }

    @Test
    fun existingFileWithPermissionStartsInstaller() {
        assertEquals(
            InstallLaunch.StartInstaller,
            InstallLaunchPolicy.decide(sdkInt = 35, canRequestPackageInstalls = true, fileExists = true),
        )
    }

    @Test
    fun preAndroidOStartsInstallerWithoutPermissionCheck() {
        assertEquals(
            InstallLaunch.StartInstaller,
            InstallLaunchPolicy.decide(sdkInt = 25, canRequestPackageInstalls = false, fileExists = true),
        )
    }

    @Test
    fun providerAuthorityPackageUriAndMimeConstants() {
        assertEquals(
            "com.github.shirorikka.takanashi.fileprovider",
            InstallLaunchPolicy.fileProviderAuthority("com.github.shirorikka.takanashi"),
        )
        assertEquals(
            "package:com.github.shirorikka.takanashi",
            InstallLaunchPolicy.settingsPackageUri("com.github.shirorikka.takanashi"),
        )
        assertEquals("application/vnd.android.package-archive", InstallLaunchPolicy.APK_MIME_TYPE)
    }
}
