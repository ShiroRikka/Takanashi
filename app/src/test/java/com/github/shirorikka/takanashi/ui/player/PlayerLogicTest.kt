package com.github.shirorikka.takanashi.ui.player

import com.github.shirorikka.takanashi.data.detail.Episode
import com.github.shirorikka.takanashi.data.detail.PlayLine
import com.github.shirorikka.takanashi.data.detail.parsePlayLines
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [PlayerLogic] 的行为测试：播放失败 → 切线路 → 全部失败的完整状态机。
 * 这是票 #5 验收标准中"播放失败 + 一键重试并切换线路 + 全部失败明确提示"
 * 的 JVM 覆盖点；纯状态变换，不依赖 ExoPlayer。
 */
class PlayerLogicTest {

    private val line1 = PlayLine(
        name = "线路1",
        episodes = listOf(
            Episode("第01集", "https://a/1.m3u8"),
            Episode("第02集", "https://a/2.m3u8"),
        ),
    )
    private val line2 = PlayLine(
        name = "线路2",
        episodes = listOf(
            Episode("第01集", "https://b/1.m3u8"),
            Episode("第02集", "https://b/2.m3u8"),
        ),
    )
    private val line3 = PlayLine(
        name = "线路3",
        episodes = listOf(Episode("第01集", "https://c/1.m3u8")),
    )
    private val multiLine = PlayLine(
        name = "线路四",
        episodes = listOf(
            Episode("第01集", "https://d/1.m3u8"),
            Episode("第02集", "https://d/2.m3u8"),
            Episode("第03集", "https://d/3.m3u8"),
        ),
    )

    @Test
    fun entersOnFirstLineFirstEpisode() {
        val state = PlayerUiState.from(listOf(line1, line2, line3))

        assertEquals(0, state.lineIndex)
        assertEquals(0, state.episodeIndex)
        assertEquals("线路1", state.currentLineName)
        assertEquals("https://a/1.m3u8", state.currentEpisode?.url)
        assertTrue(state.canPlay)
        assertFalse(state.allLinesFailed)
    }

    @Test
    fun mergedLineDisplayNameIsShownAndRetrySkipsSameLineAliases() {
        val lines = parsePlayLines(
            playFrom = "hhyun${'$'}${'$'}${'$'}hhm3u8${'$'}${'$'}${'$'}other",
            playUrl = "第01集${'$'}https://v.example/play/a1" +
                "${'$'}${'$'}${'$'}第01集${'$'}https://v.example/play/a1/index.m3u8" +
                "${'$'}${'$'}${'$'}第01集${'$'}https://other.example/1.m3u8",
        )
        assertEquals(2, lines.size)
        val state = PlayerUiState.from(lines)
        assertEquals("hhyun|hhm3u8", state.currentLineName)

        val failed = PlayerLogic.markCurrentLineFailed(state)
        assertTrue(failed.showError)
        assertFalse(failed.allLinesFailed)

        val switched = PlayerLogic.retryAndSwitchLine(failed)
        assertEquals(1, switched.lineIndex)
        assertEquals("other", switched.currentLineName)
        assertFalse(switched.showError)
        assertFalse(switched.allLinesFailed)

        val allFailed = PlayerLogic.markCurrentLineFailed(switched)
        assertTrue(allFailed.allLinesFailed)
        assertFalse(allFailed.showError)
    }

    @Test
    fun entersOnFirstPlayableLineWhenEarlierLinesHaveNoEpisodes() {
        val empty = PlayLine("空线路", emptyList())
        val state = PlayerUiState.from(listOf(empty, line2))

        assertEquals(1, state.lineIndex)
        assertEquals("https://b/1.m3u8", state.currentEpisode?.url)
    }

    @Test
    fun noPlayableLinesMeansAllFailedWithNothingToPlay() {
        val state = PlayerUiState.from(emptyList())

        assertNull(state.lineIndex)
        assertNull(state.currentEpisode)
        assertFalse(state.canPlay)
        assertTrue(state.allLinesFailed)

        val allEmpty = PlayerUiState.from(listOf(PlayLine("空", emptyList())))
        assertFalse(allEmpty.canPlay)
    }

    @Test
    fun failureShowsErrorWithoutLeavingTheFailedLine() {
        // 播放失败只进入错误态：用户保留控制权，由他点击"重试并切换线路"
        val initial = PlayerUiState.from(listOf(line1, line2))
            .let { PlayerLogic.selectEpisode(it, 1) } // 看第02集

        val afterFailure = PlayerLogic.markCurrentLineFailed(initial)

        assertTrue(afterFailure.showError)
        assertEquals(0, afterFailure.lineIndex) // 仍在失败的线路1
        assertEquals(setOf(0), afterFailure.failedLines)
        assertFalse(afterFailure.allLinesFailed)
    }

    @Test
    fun retryAndSwitchLineMovesToNextLineKeepingSameEpisodeName() {
        val failed = PlayerLogic.markCurrentLineFailed(
            PlayerLogic.selectEpisode(PlayerUiState.from(listOf(line1, line2)), 1),
        )

        val retried = PlayerLogic.retryAndSwitchLine(failed)

        assertEquals(1, retried.lineIndex)
        assertEquals("线路2", retried.currentLineName)
        assertEquals(1, retried.episodeIndex) // 同名集保持选中
        assertEquals("https://b/2.m3u8", retried.currentEpisode?.url) // 不同地址
        assertEquals(setOf(0), retried.failedLines)
        assertFalse(retried.showError)
        assertFalse(retried.allLinesFailed)
    }

    @Test
    fun retryAndSwitchLineSkipsAlreadyFailedLines() {
        val start = PlayerUiState.from(listOf(line1, line2, line3))

        val afterFirst = PlayerLogic.markCurrentLineFailed(start) // 线路1 失败
        val onLine2 = PlayerLogic.retryAndSwitchLine(afterFirst) // → 线路2
        val afterSecond = PlayerLogic.markCurrentLineFailed(onLine2) // 线路2 也失败
        val onLine3 = PlayerLogic.retryAndSwitchLine(afterSecond) // → 线路3

        assertEquals(2, onLine3.lineIndex)
        assertEquals("线路3", onLine3.currentLineName)
        assertEquals(setOf(0, 1), onLine3.failedLines)
        assertEquals(0, onLine3.episodeIndex) // 线路3 无"第02集"→ 退回第 0 集
        assertFalse(onLine3.allLinesFailed)
    }

    @Test
    fun allLinesFailedShowsClearFailureInsteadOfStayingOnError() {
        val start = PlayerUiState.from(listOf(line1, line2))

        val afterFirst = PlayerLogic.markCurrentLineFailed(start)
        val onLine2 = PlayerLogic.retryAndSwitchLine(afterFirst)
        val afterSecond = PlayerLogic.markCurrentLineFailed(onLine2)

        // 没有其他线路可切 → 进入明确失败终态，用户不会困在错误页
        assertTrue(afterSecond.allLinesFailed)
        assertFalse(afterSecond.showError)
        assertEquals(setOf(0, 1), afterSecond.failedLines)
        // 全部失败后仍停留在最后一条线路，UI 显示明确失败提示
        assertEquals(1, afterSecond.lineIndex)
    }

    @Test
    fun manualLineSwitchClearsTheAllFailedTerminalState() {
        // 用户在终态下仍可换线（UI 提供返回/换线入口），换线后重新获得控制权
        val terminal = PlayerLogic.retryAndSwitchLine(
            PlayerLogic.markCurrentLineFailed(
                PlayerLogic.retryAndSwitchLine(
                    PlayerLogic.markCurrentLineFailed(PlayerUiState.from(listOf(line1, line2))),
                ),
            ),
        )
        assertTrue(terminal.allLinesFailed)

        val recovered = PlayerLogic.selectLine(terminal, 0)

        assertFalse(recovered.allLinesFailed)
        assertEquals(0, recovered.lineIndex)
    }

    @Test
    fun retryAfterAllFailedStaysAllFailed() {
        val allFailed = PlayerLogic.markCurrentLineFailed(
            PlayerLogic.retryAndSwitchLine(
                PlayerLogic.markCurrentLineFailed(PlayerUiState.from(listOf(line1, line2))),
            ),
        )

        val again = PlayerLogic.retryAndSwitchLine(allFailed)

        assertTrue(again.allLinesFailed)
        assertEquals(allFailed.lineIndex, again.lineIndex)
    }

    @Test
    fun selectingEpisodeOnlyChangesEpisodeAndClearsError() {
        val failed = PlayerLogic.markCurrentLineFailed(PlayerUiState.from(listOf(line1, line2)))

        val state = PlayerLogic.selectEpisode(failed, 1)

        assertEquals(1, state.episodeIndex)
        assertEquals(0, state.lineIndex)
        assertEquals("https://a/2.m3u8", state.currentEpisode?.url)
        assertFalse(state.showError) // 换集即重新尝试
    }

    @Test
    fun selectingOutOfRangeEpisodeIsIgnored() {
        val state = PlayerUiState.from(listOf(line1))

        assertEquals(state, PlayerLogic.selectEpisode(state, 99))
        assertEquals(state, PlayerLogic.selectEpisode(state, -1))
    }

    @Test
    fun selectingLineKeepsSameEpisodeName() {
        val state = PlayerLogic.selectEpisode(PlayerUiState.from(listOf(line1, line2)), 1)

        val switched = PlayerLogic.selectLine(state, 1)

        assertEquals(1, switched.lineIndex)
        assertEquals(1, switched.episodeIndex)
        assertEquals("https://b/2.m3u8", switched.currentEpisode?.url)
    }

    @Test
    fun switchingToLineWithoutThatEpisodeFallsBackToFirstEpisode() {
        val state = PlayerLogic.selectEpisode(PlayerUiState.from(listOf(line1, line3)), 1)

        val switched = PlayerLogic.selectLine(state, 1)

        assertEquals(1, switched.lineIndex)
        assertEquals(0, switched.episodeIndex) // 线路3 无"第02集"
    }

    @Test
    fun selectingOutOfRangeLineIsIgnored() {
        val state = PlayerUiState.from(listOf(line1))

        assertEquals(state, PlayerLogic.selectLine(state, 5))
    }

    @Test
    fun playbackFailureClosesEpisodePanel() {
        val opened = PlayerLogic.openPanel(PlayerUiState.from(listOf(line1, line2)))

        val failed = PlayerLogic.markCurrentLineFailed(opened)

        assertFalse(failed.panelVisible)
    }

    @Test
    fun manualLineSwitchDoesNotClearFailedLineRecord() {
        val state = PlayerLogic.markCurrentLineFailed(PlayerUiState.from(listOf(line1, line2)))
            .let { PlayerLogic.selectLine(it, 0) } // 用户手动切回失败的线路1

        assertEquals(0, state.lineIndex)
        assertEquals(setOf(0), state.failedLines) // 失败记录保留
        assertFalse(state.allLinesFailed)
    }

    @Test
    fun hasPreviousEpisodeIsTrueExceptOnFirstEpisode() {
        val first = PlayerUiState.from(listOf(line1))
        assertFalse(first.hasPreviousEpisode)
        assertTrue(first.hasNextEpisode)

        val middle = PlayerLogic.selectEpisode(first, 1)
        assertTrue(middle.hasPreviousEpisode)
        assertFalse(middle.hasNextEpisode) // line1 只有 2 集

        val threeEpisodes = PlayerUiState.from(listOf(multiLine))
        val last = PlayerLogic.selectEpisode(threeEpisodes, 2)
        assertTrue(last.hasPreviousEpisode)
        assertFalse(last.hasNextEpisode)
    }

    @Test
    fun hasPreviousEpisodeIsFalseWithoutCurrentLineOrEpisode() {
        val noLines = PlayerUiState.from(emptyList())
        assertFalse(noLines.hasPreviousEpisode)
        assertFalse(noLines.hasNextEpisode)

        val noEpisode = PlayerUiState.from(listOf(line1)).copy(episodeIndex = null)
        assertFalse(noEpisode.hasPreviousEpisode)
        assertFalse(noEpisode.hasNextEpisode)
    }

    @Test
    fun previousEpisodeStepsBackOneAndIgnoresFirstEpisode() {
        val middle = PlayerLogic.selectEpisode(PlayerUiState.from(listOf(multiLine)), 1)
        val back = PlayerLogic.previousEpisode(middle)
        assertEquals(0, back.episodeIndex)
        assertEquals("https://d/1.m3u8", back.currentEpisode?.url)

        val first = PlayerUiState.from(listOf(multiLine))
        assertEquals(first, PlayerLogic.previousEpisode(first)) // 首集越界原样返回
    }

    @Test
    fun nextEpisodeStepsForwardOneAndIgnoresLastEpisode() {
        val first = PlayerUiState.from(listOf(multiLine))
        val forward = PlayerLogic.nextEpisode(first)
        assertEquals(1, forward.episodeIndex)
        assertEquals("https://d/2.m3u8", forward.currentEpisode?.url)

        val last = PlayerLogic.selectEpisode(first, 2)
        assertEquals(last, PlayerLogic.nextEpisode(last)) // 末集越界原样返回
    }

    @Test
    fun adjacentEpisodeKeysReturnStateUnchangedWithoutCurrentLineOrEpisode() {
        val noLines = PlayerUiState.from(emptyList())
        assertEquals(noLines, PlayerLogic.previousEpisode(noLines))
        assertEquals(noLines, PlayerLogic.nextEpisode(noLines))

        val noEpisode = PlayerUiState.from(listOf(line1)).copy(episodeIndex = null)
        assertEquals(noEpisode, PlayerLogic.previousEpisode(noEpisode))
        assertEquals(noEpisode, PlayerLogic.nextEpisode(noEpisode))
    }

    @Test
    fun adjacentEpisodeKeysResetPlaybackProgress() {
        val playing = PlayerUiState.from(listOf(multiLine))
            .copy(hasRenderedFirstFrame = true, isPlaying = true, positionMs = 5_000L)

        val next = PlayerLogic.nextEpisode(playing)
        assertFalse(next.hasRenderedFirstFrame)
        assertFalse(next.isPlaying)
        assertEquals(0L, next.positionMs)

        val back = PlayerLogic.previousEpisode(PlayerLogic.selectEpisode(playing, 1))
        assertFalse(back.hasRenderedFirstFrame)
        assertEquals(0, back.episodeIndex)
    }

    @Test
    fun adjacentEpisodeKeysStayWithinCurrentLine() {
        val state = PlayerUiState.from(listOf(line1, multiLine)).copy(lineIndex = 0, episodeIndex = 0)
        val forward = PlayerLogic.nextEpisode(state)
        assertEquals(0, forward.lineIndex) // 不跨线路
        assertEquals("线路1", forward.currentLineName)
    }

    @Test
    fun resetPlaybackProgressClearsRenderedFirstFrameForEpisodeLineRetryAndReplay() {
        val playing = PlayerUiState.from(listOf(line1, line2))
            .copy(hasRenderedFirstFrame = true)

        // 直接重置
        assertFalse(playing.resetPlaybackProgress().hasRenderedFirstFrame)
        // 换集
        assertFalse(PlayerLogic.selectEpisode(playing, 1).hasRenderedFirstFrame)
        // 换线
        assertFalse(PlayerLogic.selectLine(playing, 1).hasRenderedFirstFrame)
        // 重试并切换线路
        assertFalse(PlayerLogic.retryAndSwitchLine(PlayerLogic.markCurrentLineFailed(playing)).hasRenderedFirstFrame)
        // 重播
        assertFalse(PlayerLogic.replay(playing).hasRenderedFirstFrame)
        // 自动下一集
        val advanced = PlayerLogic.onPlaybackEnded(playing.copy(autoNextEpisode = true))
        assertTrue(advanced is PlaybackEndOutcome.AutoAdvance)
        assertFalse(advanced.state.hasRenderedFirstFrame)
    }
}