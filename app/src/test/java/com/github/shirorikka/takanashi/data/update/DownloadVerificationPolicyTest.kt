package com.github.shirorikka.takanashi.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [DownloadVerificationPolicy] 纯函数测试：大小上限校验与下载完成后的完整性判定
 * （SHA-256 匹配/不匹配、大小不一致、缺 digest）。
 */
class DownloadVerificationPolicyTest {

    private val sha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
    private val otherSha = "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210"

    @Test
    fun declaredSizeOverCapIsRejectedAndUnknownOrWithinCapAccepted() {
        assertNull(DownloadVerificationPolicy.checkDeclaredSize(0L))
        assertNull(DownloadVerificationPolicy.checkDeclaredSize(-1L))
        assertNull(DownloadVerificationPolicy.checkDeclaredSize(DownloadVerificationPolicy.MAX_APK_BYTES))
        assertEquals(
            DownloadVerificationPolicy.Rejection.SizeCapExceeded,
            DownloadVerificationPolicy.checkDeclaredSize(DownloadVerificationPolicy.MAX_APK_BYTES + 1L),
        )
        assertEquals(
            DownloadVerificationPolicy.Rejection.SizeCapExceeded,
            DownloadVerificationPolicy.checkDeclaredSize(1L, maxBytes = 0L),
        )
    }

    @Test
    fun responseTotalSizeOverCapIsRejected() {
        assertNull(DownloadVerificationPolicy.checkTotalSize(null))
        assertNull(DownloadVerificationPolicy.checkTotalSize(100L))
        assertNull(DownloadVerificationPolicy.checkTotalSize(DownloadVerificationPolicy.MAX_APK_BYTES))
        assertEquals(
            DownloadVerificationPolicy.Rejection.SizeCapExceeded,
            DownloadVerificationPolicy.checkTotalSize(DownloadVerificationPolicy.MAX_APK_BYTES + 1L),
        )
    }

    @Test
    fun matchingShaAndSizeIsVerified() {
        assertEquals(
            DownloadVerificationPolicy.Result.Verified,
            DownloadVerificationPolicy.verify(
                actualSha256 = sha,
                expectedSha256 = sha,
                actualBytes = 100L,
                expectedBytes = 100L,
            ),
        )
        // 大小未知（0）时只校验 SHA-256
        assertEquals(
            DownloadVerificationPolicy.Result.Verified,
            DownloadVerificationPolicy.verify(
                actualSha256 = sha.uppercase(),
                expectedSha256 = "sha256:$sha",
                actualBytes = 100L,
                expectedBytes = 0L,
            ),
        )
    }

    @Test
    fun shaMismatchIsRejected() {
        val result = DownloadVerificationPolicy.verify(
            actualSha256 = otherSha,
            expectedSha256 = sha,
            actualBytes = 100L,
            expectedBytes = 100L,
        ) as DownloadVerificationPolicy.Result.Rejected
        assertEquals(DownloadVerificationPolicy.Rejection.Sha256Mismatch, result.reason)
        assertEquals("安装包完整性校验失败", result.message)
    }

    @Test
    fun actualShaUnparseableIsRejectedAsShaMismatch() {
        val result = DownloadVerificationPolicy.verify(
            actualSha256 = null,
            expectedSha256 = sha,
            actualBytes = 100L,
            expectedBytes = 100L,
        ) as DownloadVerificationPolicy.Result.Rejected
        assertEquals(DownloadVerificationPolicy.Rejection.Sha256Mismatch, result.reason)
    }

    @Test
    fun sizeMismatchIsRejectedBeforeShaCheck() {
        val result = DownloadVerificationPolicy.verify(
            actualSha256 = sha,
            expectedSha256 = sha,
            actualBytes = 99L,
            expectedBytes = 100L,
        ) as DownloadVerificationPolicy.Result.Rejected
        assertEquals(DownloadVerificationPolicy.Rejection.SizeMismatch, result.reason)
        assertEquals("安装包大小与预期不一致", result.message)
    }

    @Test
    fun sizeCapIsRejectedEvenWhenShaMatches() {
        val result = DownloadVerificationPolicy.verify(
            actualSha256 = sha,
            expectedSha256 = sha,
            actualBytes = DownloadVerificationPolicy.MAX_APK_BYTES + 1L,
            expectedBytes = null,
        ) as DownloadVerificationPolicy.Result.Rejected
        assertEquals(DownloadVerificationPolicy.Rejection.SizeCapExceeded, result.reason)
    }

    @Test
    fun expectedSizeOverCapIsRejected() {
        val result = DownloadVerificationPolicy.verify(
            actualSha256 = sha,
            expectedSha256 = sha,
            actualBytes = 100L,
            expectedBytes = DownloadVerificationPolicy.MAX_APK_BYTES + 1L,
        ) as DownloadVerificationPolicy.Result.Rejected
        assertEquals(DownloadVerificationPolicy.Rejection.SizeCapExceeded, result.reason)
    }

    @Test
    fun missingOrInvalidExpectedShaIsRejected() {
        listOf(null, "", "sha256:bad", "not-hex").forEach { expected ->
            val result = DownloadVerificationPolicy.verify(
                actualSha256 = sha,
                expectedSha256 = expected,
                actualBytes = 100L,
                expectedBytes = 100L,
            ) as DownloadVerificationPolicy.Result.Rejected
            assertEquals("expected=$expected", DownloadVerificationPolicy.Rejection.MissingDigest, result.reason)
        }
    }

    @Test
    fun sha256HexComputesKnownDigest() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            UpdateDigest.sha256Hex("abc".toByteArray()),
        )
    }
}
