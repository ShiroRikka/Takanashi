package com.github.shirorikka.takanashi.data.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 中转代理侧广告过滤管线与“每会话首次上报”门（issue #146，规格 §2.1 / §2.4 守卫 3 / §2.8）：
 * - 先过滤再交给代理改写，被删广告分片 URL 不进入改写输入；
 * - 开关 provider 每次请求实时读取（切换只影响后续拉取），关闭时原样改写、计数 0；
 * - 解码出现替换字符（非法 UTF-8 残留）或读取开关/过滤异常时按原文改写、计数 0；
 * - 每次会话（[RelayAdReportGate.retarget] 重置）只上报首次 `count > 0`。
 */
class RelayAdFilteringTest {

    private val finalUrl = "https://cdn.example/index.m3u8"

    private val adPlaylist =
            "#EXTM3U\n" +
            "#EXTINF:5,\n" +
            "https://cdn.example/seg1.ts\n" +
            "#EXTINF:5,\n" +
            "https://cdn.example/ad/seg2.ts\n" +
            "#EXTINF:5,\n" +
            "https://cdn.example/seg3.ts\n"

    @Test
    fun filterThenRewriteFeedsFilteredTextToRewriteAndReportsRemovedCount() {
        var rewriteInput: String? = null
        var rewriteBase: String? = null
        var enabledReads = 0

        val outcome = RelayAdFiltering.filterThenRewrite(
            text = adPlaylist,
            finalUrl = finalUrl,
            adFilterEnabledProvider = { enabledReads++; true },
            rewrite = { text, base ->
                rewriteInput = text
                rewriteBase = base
                "rewritten:$text"
            },
        )

        assertEquals(1, enabledReads)
        assertEquals(finalUrl, rewriteBase)
        val filtered = rewriteInput
        assertNotNull(filtered)
        assertEquals(
            "#EXTM3U\n" +
                "#EXTINF:5,\n" +
                "https://cdn.example/seg1.ts\n" +
                "#EXTINF:5,\n" +
                "https://cdn.example/seg3.ts\n",
            filtered,
        )
        assertEquals(1, outcome.removedSegments)
        assertEquals("rewritten:$filtered", outcome.text)
    }

    @Test
    fun adFilterEnabledProviderIsReadPerInvocationSoToggleOnlyAffectsLaterFetches() {
        var enabled = false
        val seenByRewrite = mutableListOf<String>()
        fun run(): RelayPlaylistOutcome = RelayAdFiltering.filterThenRewrite(
            text = adPlaylist,
            finalUrl = finalUrl,
            adFilterEnabledProvider = { enabled },
            rewrite = { text, _ ->
                seenByRewrite += text
                text
            },
        )

        val disabled = run()
        assertEquals(adPlaylist, seenByRewrite.last())
        assertEquals(0, disabled.removedSegments)

        enabled = true
        val enabledOutcome = run()
        assertFalse(seenByRewrite.last().contains("/ad/"))
        assertEquals(1, enabledOutcome.removedSegments)

        // 再切回关闭：不影响已经发生的拉取，后续请求按原文
        enabled = false
        val disabledAgain = run()
        assertEquals(adPlaylist, seenByRewrite.last())
        assertEquals(0, disabledAgain.removedSegments)
    }

    @Test
    fun replacementCharacterFallsBackToOriginalTextWithZeroCount() {
        val broken = adPlaylist.replace("seg3.ts", "seg3\uFFFD.ts")
        var enabledReads = 0
        var rewriteInput: String? = null

        val outcome = RelayAdFiltering.filterThenRewrite(
            text = broken,
            finalUrl = finalUrl,
            adFilterEnabledProvider = { enabledReads++; true },
            rewrite = { text, _ ->
                rewriteInput = text
                text
            },
        )

        assertEquals(broken, rewriteInput)
        assertEquals(0, outcome.removedSegments)
        // 开关 provider 照常每次请求读取一次；替换字符由 HlsAdFilter 守卫 3 回落原文（计数 0）
        assertEquals(1, enabledReads)
    }

    @Test
    fun providerFailureFallsBackToOriginalTextAndZeroCount() {
        var rewriteInput: String? = null

        val outcome = RelayAdFiltering.filterThenRewrite(
            text = adPlaylist,
            finalUrl = finalUrl,
            adFilterEnabledProvider = { throw IllegalStateException("preference unavailable") },
            rewrite = { text, _ ->
                rewriteInput = text
                text
            },
        )

        assertEquals(adPlaylist, rewriteInput)
        assertEquals(adPlaylist, outcome.text)
        assertEquals(0, outcome.removedSegments)
    }

    @Test
    fun nonPositiveOrMissingAdSegmentsRewriteUnchangedWithZeroCount() {
        val noAds = "#EXTM3U\n#EXTINF:5,\nhttps://cdn.example/seg1.ts\n"
        val outcome = RelayAdFiltering.filterThenRewrite(
            text = noAds,
            finalUrl = finalUrl,
            adFilterEnabledProvider = { true },
            rewrite = { text, _ -> "proxied:$text" },
        )

        assertEquals("proxied:$noAds", outcome.text)
        assertEquals(0, outcome.removedSegments)
    }

    @Test
    fun reportGateOnlyReportsFirstPositiveCountPerSession() {
        val reported = mutableListOf<Int>()
        val gate = RelayAdReportGate()
        gate.retarget { reported += it }

        assertFalse(gate.report(0))
        assertFalse(gate.report(-3))
        assertTrue(reported.isEmpty())

        assertTrue(gate.report(3))
        assertFalse(gate.report(5))
        assertFalse(gate.report(1))
        assertEquals(listOf(3), reported)
    }

    @Test
    fun reportGateRetargetResetsSessionAndReplacesCallback() {
        val firstSession = mutableListOf<Int>()
        val secondSession = mutableListOf<Int>()
        val gate = RelayAdReportGate()

        gate.retarget { firstSession += it }
        assertTrue(gate.report(2))

        gate.retarget { secondSession += it }
        assertTrue(gate.report(4))
        assertFalse(gate.report(6))

        assertEquals(listOf(2), firstSession)
        assertEquals(listOf(4), secondSession)
    }

    @Test
    fun reportGateWithoutCallbackAndThrowingCallbackStillCountsAsReported() {
        val gate = RelayAdReportGate()

        gate.retarget(null)
        assertTrue(gate.report(1))
        assertFalse(gate.report(2))

        gate.retarget { throw IllegalStateException("callback boom") }
        assertTrue(gate.report(3))
        assertFalse(gate.report(4))
    }
}
