package com.github.shirorikka.takanashi.ui.player

import com.github.shirorikka.takanashi.data.config.PlaySource
import com.github.shirorikka.takanashi.data.detail.Episode
import com.github.shirorikka.takanashi.data.detail.MovieDetail
import com.github.shirorikka.takanashi.data.detail.PlayLine
import com.github.shirorikka.takanashi.data.detail.parsePlayLines
import com.github.shirorikka.takanashi.data.user.PlayRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [PlaybackResumeController] 行为测试（issue #36，issue #37 复用）：从一条播放记录续播前
 * 校验来源与记录有效性——来源存在且启用、详情可拉取、线路与集下标在范围内——成功时以
 * 记录中的线路/集与影片元信息启动播放；任一环节失效返回对应结果且不启动播放、不崩溃；
 * 协程取消向上传播。
 */
class PlaybackResumeControllerTest {

    private val apiA = "https://a.example/api.php/provide/vod"
    private val apiB = "https://b.example/api.php/provide/vod"
    private val sourceA = PlaySource(ruleId = apiA, name = "源A", api = apiA)
    private val sourceB = PlaySource(ruleId = apiB, name = "源B", api = apiB)

    private val line1 = PlayLine("线路1", listOf(Episode("第01集", "https://a/1.m3u8"), Episode("第02集", "https://a/2.m3u8")))
    private val line2 = PlayLine("线路2", listOf(Episode("第01集", "https://b/1.m3u8")))
    private val detail = MovieDetail(
        title = "详情片名",
        posterUrl = "https://img.example/detail.jpg",
        synopsis = null,
        lines = listOf(line1, line2),
        year = "2025",
        remarks = "更新至2集",
    )

    private data class Started(
        val lines: List<PlayLine>,
        val lineIndex: Int,
        val episodeIndex: Int,
        val movie: PlaybackMovieInfo,
    )

    private fun record(
        ruleId: String = apiA,
        vodId: String = "vod-1",
        title: String = "记录片名",
        lineIndex: Int = 0,
        lineName: String = "线路1",
        episodeIndex: Int = 1,
        episodeName: String = "第02集",
        completed: Boolean = false,
    ) = PlayRecord(
        ruleId = ruleId,
        vodId = vodId,
        title = title,
        posterUrl = "https://img.example/record.jpg",
        year = "2024",
        remarks = "旧备注",
        lineIndex = lineIndex,
        lineName = lineName,
        episodeIndex = episodeIndex,
        episodeName = episodeName,
        positionMs = 120_000L,
        durationMs = 1_000_000L,
        completed = completed,
        updatedAtMillis = 500L,
    )

    @Test
    fun resumeFetchesDetailWithRecordedSourceAndStartsPlaybackAtRecordedLineAndEpisode() = runTest {
        val requests = mutableListOf<Pair<PlaySource, String>>()
        val controller = PlaybackResumeController { source, vodId ->
            requests += source to vodId
            detail
        }
        var started: Started? = null

        val outcome = controller.resume(
            record = record(lineIndex = 1, lineName = "线路2", episodeIndex = 0, episodeName = "第01集"),
            sources = listOf(sourceA, sourceB),
            enabledSourceApis = setOf(apiA, apiB),
        ) { lines, lineIndex, episodeIndex, movie ->
            started = Started(lines, lineIndex, episodeIndex, movie)
        }

        assertEquals(ResumeResult.Success, outcome)
        assertEquals(listOf(sourceA to "vod-1"), requests)
        val actual = started!!
        assertEquals(detail.lines, actual.lines)
        assertEquals(1, actual.lineIndex)
        assertEquals(0, actual.episodeIndex)
        assertEquals(
            PlaybackMovieInfo(
                ruleId = apiA,
                vodId = "vod-1",
                title = "详情片名",
                posterUrl = "https://img.example/detail.jpg",
                year = "2025",
                remarks = "更新至2集",
            ),
            actual.movie,
        )
    }

    @Test
    fun resumeUsesMergedLinesAndMergedLineIndex() = runTest {
        val mergedLines = parsePlayLines(
            playFrom = "hhyun${'$'}${'$'}${'$'}hhm3u8${'$'}${'$'}${'$'}other",
            playUrl = "第01集${'$'}https://v.example/play/a1#第02集${'$'}https://v.example/play/a2" +
                "${'$'}${'$'}${'$'}第1集${'$'}https://v.example/play/a1/index.m3u8#第2集${'$'}https://v.example/play/a2/index.m3u8" +
                "${'$'}${'$'}${'$'}第01集${'$'}https://other.example/1.m3u8",
        )
        assertEquals(2, mergedLines.size)
        val controller = PlaybackResumeController { _, _ -> detail.copy(lines = mergedLines) }
        var started: Started? = null

        val outcome = controller.resume(
            record(lineIndex = 0, lineName = "hhyun|hhm3u8", episodeIndex = 1, episodeName = "第02集"),
            listOf(sourceA),
            setOf(apiA),
        ) { lines, lineIndex, episodeIndex, movie ->
            started = Started(lines, lineIndex, episodeIndex, movie)
        }

        assertEquals(ResumeResult.Success, outcome)
        val actual = started!!
        assertEquals(mergedLines, actual.lines)
        assertEquals(0, actual.lineIndex)
        assertEquals(1, actual.episodeIndex)
        assertEquals("hhyun|hhm3u8", actual.lines[actual.lineIndex].displayName)

        var startedOnSecond: Started? = null
        val secondOutcome = controller.resume(
            record(lineIndex = 1, lineName = "other", episodeIndex = 0, episodeName = "第01集"),
            listOf(sourceA),
            setOf(apiA),
        ) { lines, lineIndex, episodeIndex, movie ->
            startedOnSecond = Started(lines, lineIndex, episodeIndex, movie)
        }

        assertEquals(ResumeResult.Success, secondOutcome)
        assertEquals(1, startedOnSecond!!.lineIndex)
        assertEquals("other", startedOnSecond!!.lines[1].displayName)
    }

    @Test
    fun sourceMissingFromCurrentConfigReturnsSourceMissingWithoutFetchingOrStarting() = runTest {
        var fetched = 0
        val controller = PlaybackResumeController { _, _ ->
            fetched++
            detail
        }
        var started: Started? = null

        val outcome = controller.resume(record(ruleId = apiB), listOf(sourceA), setOf(apiA)) { lines, li, ei, movie ->
            started = Started(lines, li, ei, movie)
        }

        assertEquals(ResumeResult.SourceMissing, outcome)
        assertEquals(0, fetched)
        assertNull(started)
    }

    @Test
    fun coreConfigEmptyReturnsSourceMissing() = runTest {
        val controller = PlaybackResumeController { _, _ -> detail }
        var started: Started? = null

        val outcome = controller.resume(record(), emptyList(), emptySet()) { lines, li, ei, movie ->
            started = Started(lines, li, ei, movie)
        }

        assertEquals(ResumeResult.SourceMissing, outcome)
        assertNull(started)
    }

    @Test
    fun disabledSourceReturnsSourceDisabledWithoutFetchingOrStarting() = runTest {
        var fetched = 0
        val controller = PlaybackResumeController { _, _ ->
            fetched++
            detail
        }
        var started: Started? = null

        val outcome = controller.resume(record(), listOf(sourceA, sourceB), setOf(apiB)) { lines, li, ei, movie ->
            started = Started(lines, li, ei, movie)
        }

        assertEquals(ResumeResult.SourceDisabled, outcome)
        assertEquals(0, fetched)
        assertNull(started)
    }

    @Test
    fun nullEnabledSetSkipsEnabledCheckAndResumes() = runTest {
        val controller = PlaybackResumeController { _, _ -> detail }
        var started: Started? = null

        val outcome = controller.resume(record(), listOf(sourceA), enabledSourceApis = null) { lines, li, ei, movie ->
            started = Started(lines, li, ei, movie)
        }

        assertEquals(ResumeResult.Success, outcome)
        assertEquals(1, started!!.episodeIndex)
    }

    @Test
    fun detailFetchFailureReturnsDetailFailedWithoutStarting() = runTest {
        val controller = PlaybackResumeController { _, _ -> throw IllegalStateException("network down") }
        var started: Started? = null

        val outcome = controller.resume(record(), listOf(sourceA), setOf(apiA)) { lines, li, ei, movie ->
            started = Started(lines, li, ei, movie)
        }

        assertEquals(ResumeResult.DetailFailed, outcome)
        assertNull(started)
    }

    @Test
    fun outOfRangeLineIndexReturnsRecordInvalid() = runTest {
        val controller = PlaybackResumeController { _, _ -> detail }
        var started: Started? = null

        val outcome = controller.resume(
            record(lineIndex = 2, lineName = "已删除的线路"),
            listOf(sourceA),
            setOf(apiA),
        ) { lines, li, ei, movie ->
            started = Started(lines, li, ei, movie)
        }

        assertEquals(ResumeResult.RecordInvalid, outcome)
        assertNull(started)
    }

    @Test
    fun outOfRangeEpisodeIndexReturnsRecordInvalid() = runTest {
        val controller = PlaybackResumeController { _, _ -> detail }
        var started: Started? = null

        // 第 0 条线路只有 2 集，记录指向第 3 集（下标 2）
        val outcome = controller.resume(
            record(lineIndex = 0, episodeIndex = 2, episodeName = "第03集"),
            listOf(sourceA),
            setOf(apiA),
        ) { lines, li, ei, movie ->
            started = Started(lines, li, ei, movie)
        }

        assertEquals(ResumeResult.RecordInvalid, outcome)
        assertNull(started)
    }

    @Test
    fun negativeLineOrEpisodeIndexReturnsRecordInvalid() = runTest {
        val controller = PlaybackResumeController { _, _ -> detail }
        var started: Started? = null

        val badLine = controller.resume(record(lineIndex = -1), listOf(sourceA), setOf(apiA)) { lines, li, ei, movie ->
            started = Started(lines, li, ei, movie)
        }
        val badEpisode = controller.resume(record(episodeIndex = -1), listOf(sourceA), setOf(apiA)) { lines, li, ei, movie ->
            started = Started(lines, li, ei, movie)
        }

        assertEquals(ResumeResult.RecordInvalid, badLine)
        assertEquals(ResumeResult.RecordInvalid, badEpisode)
        assertNull(started)
    }

    @Test
    fun blankRecordKeyReturnsRecordInvalidWithoutTouchingSources() = runTest {
        var fetched = 0
        val controller = PlaybackResumeController { _, _ ->
            fetched++
            detail
        }
        var started: Started? = null

        val blankApi = controller.resume(record(ruleId = " "), listOf(sourceA), setOf(apiA)) { lines, li, ei, movie ->
            started = Started(lines, li, ei, movie)
        }
        val blankVod = controller.resume(record(vodId = ""), listOf(sourceA), setOf(apiA)) { lines, li, ei, movie ->
            started = Started(lines, li, ei, movie)
        }

        assertEquals(ResumeResult.RecordInvalid, blankApi)
        assertEquals(ResumeResult.RecordInvalid, blankVod)
        assertEquals(0, fetched)
        assertNull(started)
    }

    @Test
    fun completedRecordStillStartsPlaybackSoPlayerCanRestartFromBeginning() = runTest {
        val controller = PlaybackResumeController { _, _ -> detail }
        var started: Started? = null

        val outcome = controller.resume(record(completed = true), listOf(sourceA), setOf(apiA)) { lines, li, ei, movie ->
            started = Started(lines, li, ei, movie)
        }

        assertEquals(ResumeResult.Success, outcome)
        assertEquals(1, started!!.episodeIndex)
    }

    @Test
    fun movieMetadataFallsBackToRecordWhenDetailLacksFields() = runTest {
        val sparseDetail = MovieDetail(
            title = "  ",
            posterUrl = null,
            synopsis = null,
            lines = listOf(line1),
            year = null,
            remarks = null,
        )
        val controller = PlaybackResumeController { _, _ -> sparseDetail }
        var started: Started? = null

        val outcome = controller.resume(record(), listOf(sourceA), setOf(apiA)) { lines, li, ei, movie ->
            started = Started(lines, li, ei, movie)
        }

        assertEquals(ResumeResult.Success, outcome)
        assertEquals(
            PlaybackMovieInfo(
                ruleId = apiA,
                vodId = "vod-1",
                title = "记录片名",
                posterUrl = "https://img.example/record.jpg",
                year = "2024",
                remarks = "旧备注",
            ),
            started!!.movie,
        )
    }

    @Test
    fun whitespacePaddedRecordKeyIsTrimmedBeforeMatchingSource() = runTest {
        val controller = PlaybackResumeController { _, _ -> detail }
        var started: Started? = null

        val outcome = controller.resume(
            record(ruleId = " $apiA ", vodId = " vod-1 "),
            listOf(sourceA),
            setOf(apiA),
        ) { lines, li, ei, movie ->
            started = Started(lines, li, ei, movie)
        }

        assertEquals(ResumeResult.Success, outcome)
        assertEquals(apiA, started!!.movie.ruleId)
        assertEquals("vod-1", started!!.movie.vodId)
    }

    @Test
    fun cancellationDuringDetailFetchPropagatesAndDoesNotStartPlayback() = runTest {
        val controller = PlaybackResumeController { _, _ -> throw CancellationException("cancelled") }
        var started: Started? = null

        var thrown: CancellationException? = null
        try {
            controller.resume(record(), listOf(sourceA), setOf(apiA)) { lines, li, ei, movie ->
                started = Started(lines, li, ei, movie)
            }
        } catch (cause: CancellationException) {
            thrown = cause
        }

        assertTrue(thrown != null)
        assertNull(started)
    }
}
