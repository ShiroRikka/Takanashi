package com.github.shirorikka.takanashi.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [DownloadPlanner] 纯函数测试：镜像优先候选顺序（仅直连 digest 存在时）、
 * 无 digest 不提供下载计划、资产文件名清洗。
 */
class DownloadPlannerTest {

    private val sha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

    private val asset = ReleaseAsset(
        name = "Takanashi-2.0.0.apk",
        downloadUrl = "https://github.com/ShiroRikka/Takanashi/releases/download/v2.0.0/Takanashi-2.0.0.apk",
        sizeBytes = 12_345_678L,
        contentType = "application/vnd.android.package-archive",
        digest = "sha256:$sha",
    )

    @Test
    fun planUsesMirrorFirstThenOfficialDirectWhenDigestExists() {
        val plan = DownloadPlanner.plan(asset, expectedSha256 = "sha256:${sha.uppercase()}")!!

        assertEquals(
            listOf(
                "https://gh-proxy.com/${asset.downloadUrl}",
                "https://gh-proxy.org/${asset.downloadUrl}",
                asset.downloadUrl,
            ),
            plan.candidateUrls,
        )
        assertEquals(sha, plan.expectedSha256)
        assertEquals("Takanashi-2.0.0.apk", plan.fileName)
        assertEquals(asset.sizeBytes, plan.expectedBytes)
    }

    @Test
    fun planFallsBackToAssetDigestWhenExpectedShaMissing() {
        val plan = DownloadPlanner.plan(asset, expectedSha256 = null)!!
        assertEquals(sha, plan.expectedSha256)
    }

    @Test
    fun planIsNullWithoutValidDigest() {
        assertNull(DownloadPlanner.plan(asset.copy(digest = null), expectedSha256 = null))
        assertNull(DownloadPlanner.plan(asset.copy(digest = null), expectedSha256 = ""))
        assertNull(DownloadPlanner.plan(asset.copy(digest = null), expectedSha256 = "sha256:bad"))
        assertNull(DownloadPlanner.plan(asset.copy(digest = null), expectedSha256 = "not-hex"))
    }

    @Test
    fun planRejectsNonHttpDownloadUrl() {
        assertNull(DownloadPlanner.plan(asset.copy(downloadUrl = "file:///sdcard/evil.apk"), sha))
        assertNull(DownloadPlanner.plan(asset.copy(downloadUrl = "javascript:alert(1)"), sha))
        assertNull(DownloadPlanner.plan(asset.copy(downloadUrl = " "), sha))
    }

    @Test
    fun sanitizeStripsPathComponentsAndTraversal() {
        assertEquals("evil.apk", DownloadPlanner.sanitizeFileName("../../evil.apk"))
        assertEquals("evil.apk", DownloadPlanner.sanitizeFileName("..\\..\\evil.apk"))
        assertEquals("c.apk", DownloadPlanner.sanitizeFileName("a/b\\c.apk"))
        assertEquals("evil.apk", DownloadPlanner.sanitizeFileName("/data/local/evil.apk"))
        assertEquals("update.apk", DownloadPlanner.sanitizeFileName(".."))
        assertEquals("update.apk", DownloadPlanner.sanitizeFileName("."))
        assertEquals("update.apk", DownloadPlanner.sanitizeFileName(""))
        assertEquals("update.apk", DownloadPlanner.sanitizeFileName("   "))
    }

    @Test
    fun sanitizeKeepsSafeAsciiAndReplacesUnsafeCharacters() {
        assertEquals("Takanashi-2.0.0.apk", DownloadPlanner.sanitizeFileName("Takanashi-2.0.0.apk"))
        assertEquals("Takanashi_2.0.0.apk", DownloadPlanner.sanitizeFileName("Takanashi 2.0.0.apk"))
        assertEquals("app_v2_.apk", DownloadPlanner.sanitizeFileName("app:v2?.apk"))
        assertEquals("Takanashi.apk", DownloadPlanner.sanitizeFileName("Takanashi.apk\u0000\n"))
        assertEquals("___.apk", DownloadPlanner.sanitizeFileName("更新包.apk"))
        assertEquals("Takanashi.apk", DownloadPlanner.sanitizeFileName("  Takanashi.apk  "))
    }

    @Test
    fun sanitizeAppendsApkSuffixAndBoundsLength() {
        assertEquals("Takanashi.bin.apk", DownloadPlanner.sanitizeFileName("Takanashi.bin"))
        val longName = "a".repeat(300) + ".apk"
        val sanitized = DownloadPlanner.sanitizeFileName(longName)
        assertTrue(sanitized.length <= DownloadPlanner.MAX_FILE_NAME_LENGTH)
        assertTrue(sanitized.endsWith(".apk"))
    }
}
