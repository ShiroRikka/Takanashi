package com.github.shirorikka.takanashi.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatePoliciesTest {

    private val shaA = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    private val shaB = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"

    private fun apk(
        name: String,
        size: Long = 1_000L,
        digest: String? = null,
        url: String = "https://github.com/ShiroRikka/Takanashi/releases/download/v1.0.0/$name",
    ) = ReleaseAsset(name = name, downloadUrl = url, sizeBytes = size, digest = digest)

    // ---- SHA-256 格式判定 ----

    @Test
    fun sha256FormatAcceptsOnly64HexChars() {
        assertTrue(UpdateDigest.isValidSha256(shaA))
        assertTrue(UpdateDigest.isValidSha256(shaA.uppercase()))
        assertTrue(UpdateDigest.isValidSha256("  $shaA  "))
        assertFalse(UpdateDigest.isValidSha256(null))
        assertFalse(UpdateDigest.isValidSha256(""))
        assertFalse(UpdateDigest.isValidSha256("abc"))
        assertFalse(UpdateDigest.isValidSha256(shaA.dropLast(1)))
        assertFalse(UpdateDigest.isValidSha256(shaA + "a"))
        assertFalse(UpdateDigest.isValidSha256(shaA.dropLast(1) + "g"))
        assertFalse(UpdateDigest.isValidSha256("sha256:$shaA"))
    }

    @Test
    fun digestParseAcceptsBareHexOrSha256PrefixedValue() {
        assertEquals(shaA, UpdateDigest.parseHex(shaA))
        assertEquals(shaA, UpdateDigest.parseHex("sha256:$shaA"))
        assertEquals(shaA, UpdateDigest.parseHex("SHA256:${shaA.uppercase()}"))
        assertNull(UpdateDigest.parseHex("sha512:$shaA"))
        assertNull(UpdateDigest.parseHex("sha256:abc"))
        assertNull(UpdateDigest.parseHex(null))
    }

    // ---- 资产选择 ----

    @Test
    fun selectsUniversalOrGenericApkOverArchSpecific() {
        val assets = listOf(
            apk("Takanashi-1.0.0-arm64-v8a.apk", size = 70_000L),
            apk("Takanashi-1.0.0.apk", size = 80_000L),
        )
        assertEquals("Takanashi-1.0.0.apk", UpdateAssetPolicy.selectPreferredApk(assets)!!.name)

        val withUniversal = listOf(
            apk("Takanashi-1.0.0-arm64-v8a.apk", size = 90_000L),
            apk("Takanashi-1.0.0-universal.apk", size = 80_000L),
        )
        assertEquals("Takanashi-1.0.0-universal.apk", UpdateAssetPolicy.selectPreferredApk(withUniversal)!!.name)
    }

    @Test
    fun arm64BeatsNonArm64ArchSpecificApk() {
        val assets = listOf(
            apk("Takanashi-1.0.0-x86_64.apk", size = 90_000L),
            apk("Takanashi-1.0.0-arm64-v8a.apk", size = 70_000L),
        )
        assertEquals("Takanashi-1.0.0-arm64-v8a.apk", UpdateAssetPolicy.selectPreferredApk(assets)!!.name)
    }

    @Test
    fun largerSizeBreaksTiesWithinSamePreferenceTier() {
        val assets = listOf(
            apk("Takanashi-1.0.0-arm64-v8a.apk", size = 70_000L),
            apk("Takanashi-1.0.0-arm64.apk", size = 75_000L),
        )
        assertEquals("Takanashi-1.0.0-arm64.apk", UpdateAssetPolicy.selectPreferredApk(assets)!!.name)
    }

    @Test
    fun ignoresNonApkAssetsAndReturnsNullWhenNoApk() {
        val assets = listOf(
            ReleaseAsset("checksums.txt", "https://example.test/checksums.txt"),
            ReleaseAsset("build-metadata.json", "https://example.test/build-metadata.json"),
        )
        assertNull(UpdateAssetPolicy.selectPreferredApk(assets))
        val mixed = assets + apk("Takanashi-1.0.0.apk", size = 10L)
        assertEquals("Takanashi-1.0.0.apk", UpdateAssetPolicy.selectPreferredApk(mixed)!!.name)
    }

    // ---- resolveExpectedSha256 ----

    @Test
    fun expectedSha256PrefersAssetDigestOverBuildMetadata() {
        val asset = apk("Takanashi-1.0.0.apk", digest = "sha256:$shaA")
        val metadata = ReleaseBuildMetadata(
            artifacts = listOf(ReleaseBuildArtifact("Takanashi-1.0.0.apk", shaB, 1L)),
        )
        assertEquals(shaA, UpdateAssetPolicy.resolveExpectedSha256(asset, metadata))
    }

    @Test
    fun expectedSha256FallsBackToMetadataArtifactMatchingAssetName() {
        val asset = apk("Takanashi-1.0.0.apk")
        val metadata = ReleaseBuildMetadata(
            artifacts = listOf(ReleaseBuildArtifact("Takanashi-1.0.0.APK", shaB, 1L)),
        )
        assertEquals(shaB, UpdateAssetPolicy.resolveExpectedSha256(asset, metadata))
    }

    @Test
    fun expectedSha256FallsBackToMetadataApkSha256WhenArtifactAbsent() {
        val asset = apk("Takanashi-1.0.0.apk")
        val metadata = ReleaseBuildMetadata(apkSha256 = shaB)
        assertEquals(shaB, UpdateAssetPolicy.resolveExpectedSha256(asset, metadata))
    }

    @Test
    fun expectedSha256ReturnsNullWhenNoValidDigestAvailable() {
        val asset = apk("Takanashi-1.0.0.apk", digest = "sha256:bad")
        assertNull(UpdateAssetPolicy.resolveExpectedSha256(asset, null))
        val metadata = ReleaseBuildMetadata(
            artifacts = listOf(ReleaseBuildArtifact("other.apk", shaB, 1L)),
            apkSha256 = null,
        )
        assertNull(UpdateAssetPolicy.resolveExpectedSha256(asset, metadata))
    }

    // ---- 安装动作判定 ----

    @Test
    fun installActionOpensSettingsWithoutPermissionOnAndroidOAndAbove() {
        assertEquals(
            InstallAction.OPEN_UNKNOWN_SOURCES_SETTINGS,
            InstallActionPolicy.decide(sdkInt = 26, canRequestPackageInstalls = false),
        )
        assertEquals(
            InstallAction.OPEN_UNKNOWN_SOURCES_SETTINGS,
            InstallActionPolicy.decide(sdkInt = 37, canRequestPackageInstalls = false),
        )
    }

    @Test
    fun installActionStartsInstallWithPermissionOrBeforeAndroidO() {
        assertEquals(
            InstallAction.START_INSTALL,
            InstallActionPolicy.decide(sdkInt = 26, canRequestPackageInstalls = true),
        )
        assertEquals(
            InstallAction.START_INSTALL,
            InstallActionPolicy.decide(sdkInt = 35, canRequestPackageInstalls = true),
        )
        assertEquals(
            InstallAction.START_INSTALL,
            InstallActionPolicy.decide(sdkInt = 25, canRequestPackageInstalls = false),
        )
    }
}
