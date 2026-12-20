package com.github.shirorikka.takanashi.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [DownloadResumePolicy] 纯函数测试：HTTP Range 请求头构造、Content-Range 解析与
 * 响应状态处置（206 续写 / 200 从头重下 / 416 丢弃 .part 重下 / 其它失败）。
 */
class DownloadResumePolicyTest {

    @Test
    fun rangeHeaderIsNullForEmptyPartFileAndBytesFromOffsetOtherwise() {
        assertNull(DownloadResumePolicy.rangeHeader(0L))
        assertNull(DownloadResumePolicy.rangeHeader(-5L))
        assertEquals("bytes=1-", DownloadResumePolicy.rangeHeader(1L))
        assertEquals("bytes=1024-", DownloadResumePolicy.rangeHeader(1024L))
    }

    @Test
    fun contentRangeParsesStartAndTotal() {
        assertEquals(100L, DownloadResumePolicy.parseContentRangeStart("bytes 100-199/200"))
        assertEquals(200L, DownloadResumePolicy.parseContentRangeTotal("bytes 100-199/200"))
        assertEquals(100L, DownloadResumePolicy.parseContentRangeStart("bytes 100-199/*"))
        assertNull(DownloadResumePolicy.parseContentRangeTotal("bytes 100-199/*"))
        assertNull(DownloadResumePolicy.parseContentRangeStart(null))
        assertNull(DownloadResumePolicy.parseContentRangeStart(""))
        assertNull(DownloadResumePolicy.parseContentRangeStart("bytes */200"))
        assertNull(DownloadResumePolicy.parseContentRangeStart("garbage"))
        assertNull(DownloadResumePolicy.parseContentRangeTotal("garbage"))
    }

    @Test
    fun partialContentAppendsOnlyWhenContentRangeMatchesExistingBytes() {
        assertEquals(
            DownloadResumePolicy.ResponseDisposition.APPEND_FROM_EXISTING,
            DownloadResumePolicy.decideResponse(
                statusCode = 206,
                existingBytes = 100L,
                contentRangeStart = 100L,
            ),
        )
        assertEquals(
            DownloadResumePolicy.ResponseDisposition.FAIL,
            DownloadResumePolicy.decideResponse(
                statusCode = 206,
                existingBytes = 100L,
                contentRangeStart = 0L,
            ),
        )
        assertEquals(
            DownloadResumePolicy.ResponseDisposition.FAIL,
            DownloadResumePolicy.decideResponse(
                statusCode = 206,
                existingBytes = 100L,
                contentRangeStart = null,
            ),
        )
        assertEquals(
            DownloadResumePolicy.ResponseDisposition.FAIL,
            DownloadResumePolicy.decideResponse(
                statusCode = 206,
                existingBytes = 0L,
                contentRangeStart = 0L,
            ),
        )
    }

    @Test
    fun okResponseRestartsFromZeroIgnoringRange() {
        assertEquals(
            DownloadResumePolicy.ResponseDisposition.RESTART_FROM_ZERO,
            DownloadResumePolicy.decideResponse(
                statusCode = 200,
                existingBytes = 100L,
                contentRangeStart = null,
            ),
        )
        assertEquals(
            DownloadResumePolicy.ResponseDisposition.RESTART_FROM_ZERO,
            DownloadResumePolicy.decideResponse(
                statusCode = 200,
                existingBytes = 0L,
                contentRangeStart = null,
            ),
        )
    }

    @Test
    fun rangeNotSatisfiableRestartsOnlyWhenPartFileExists() {
        assertEquals(
            DownloadResumePolicy.ResponseDisposition.RESTART_FROM_ZERO,
            DownloadResumePolicy.decideResponse(
                statusCode = 416,
                existingBytes = 100L,
                contentRangeStart = null,
            ),
        )
        assertEquals(
            DownloadResumePolicy.ResponseDisposition.FAIL,
            DownloadResumePolicy.decideResponse(
                statusCode = 416,
                existingBytes = 0L,
                contentRangeStart = null,
            ),
        )
    }

    @Test
    fun otherStatusCodesFail() {
        listOf(400, 403, 404, 429, 500, 503).forEach { status ->
            assertEquals(
                "status $status",
                DownloadResumePolicy.ResponseDisposition.FAIL,
                DownloadResumePolicy.decideResponse(
                    statusCode = status,
                    existingBytes = 100L,
                    contentRangeStart = null,
                ),
            )
        }
    }
}
