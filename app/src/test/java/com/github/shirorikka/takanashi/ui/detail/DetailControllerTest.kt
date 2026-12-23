package com.github.shirorikka.takanashi.ui.detail

import com.github.shirorikka.takanashi.data.config.PlaySource
import com.github.shirorikka.takanashi.data.detail.DetailRepository
import com.github.shirorikka.takanashi.data.search.MovieSourceCandidate
import com.github.shirorikka.takanashi.data.source.ScriptedSourceApi
import com.github.shirorikka.takanashi.data.source.SourceApi
import com.github.shirorikka.takanashi.data.speed.FakeSpeedProbeClient
import com.github.shirorikka.takanashi.data.speed.LineSpeedTestRunner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [DetailController] 源候选交接与详情内切换源测试（issue #22/#26）：从聚合卡片打开详情时
 * 同片其他源候选随状态保存；从收藏/进程重建等无候选入口打开时仅主源；
 * 加载失败保留候选供重试沿用，[DetailController.failOpen] 清空候选并进入错误态；
 * 切换源取消旧请求、成功后重置线路/集，失败仅影响当前源且可重试/切回。
 */
class DetailControllerTest {

    private val sourceA = PlaySource(ruleId = "https://a.example/api.php/provide/vod", name = "源A", api = "https://a.example/api.php/provide/vod")
    private val sourceB = PlaySource(ruleId = "https://b.example/api.php/provide/vod", name = "源B", api = "https://b.example/api.php/provide/vod")
    private val noopSpeedTestRunner = LineSpeedTestRunner(FakeSpeedProbeClient())

    private fun videolistUrl(source: PlaySource, vodId: String) =
        "${source.api}?ac=videolist&ids=$vodId"

    private fun detailUrl(source: PlaySource, vodId: String) =
        "${source.api}?ac=detail&ids=$vodId"

    private fun detailJson(
        vodId: String = "a1",
        name: String = "测试影片",
        lines: List<Pair<String, Int>> = listOf("m3u8" to 1),
    ): String {
        val from = lines.joinToString("\$\$\$") { it.first }
        val playUrl = lines.mapIndexed { lineIndex, (_, count) ->
            (1..count).joinToString("#") { ep ->
                "第0${ep}集\$https://cdn.example/$vodId/line${lineIndex + 1}/$ep.m3u8"
            }
        }.joinToString("\$\$\$")
        return """{"code":1,"list":[{"vod_id":"$vodId","vod_name":"$name","vod_play_from":"$from","vod_play_url":"$playUrl"}]}"""
    }

    private fun candidates() = listOf(
        MovieSourceCandidate(
            source = sourceB,
            vodId = "b1",
            episodeCount = 30,
            title = "测试影片",
            posterUrl = "https://b.example/p.jpg",
            year = "2024",
            remarks = "更新至30集",
        ),
    )

    @Test
    fun openStoresSearchCandidatesAlongsidePrimarySource() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf("${sourceA.api}?ac=videolist&ids=a1" to detailJson()),
        )
        val controller = DetailController(
            repository = DetailRepository(api),
            speedTestRunner = noopSpeedTestRunner,
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )

        controller.open(sourceA, "a1", candidates())

        val state = controller.state.value
        assertFalse(state.loading)
        assertFalse(state.error)
        assertEquals("测试影片", state.detail?.title)
        assertEquals(candidates(), state.candidates)
    }

    @Test
    fun openWithoutCandidatesLeavesOnlyPrimarySource() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf("${sourceA.api}?ac=videolist&ids=a1" to detailJson()),
        )
        val controller = DetailController(
            repository = DetailRepository(api),
            speedTestRunner = noopSpeedTestRunner,
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )

        // 既有调用点（收藏、进程重建、重试）不带候选：只展示主源
        controller.open(sourceA, "a1")

        val state = controller.state.value
        assertEquals("测试影片", state.detail?.title)
        assertTrue(state.candidates.isEmpty())
    }

    @Test
    fun failedOpenKeepsCandidatesForRetryAndFailOpenClearsThem() = runTest {
        val api = ScriptedSourceApi(responses = emptyMap())
        val controller = DetailController(
            repository = DetailRepository(api),
            speedTestRunner = noopSpeedTestRunner,
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )

        controller.open(sourceA, "a1", candidates())

        val failed = controller.state.value
        assertFalse(failed.loading)
        assertTrue(failed.error)
        assertNull(failed.detail)
        assertEquals(candidates(), failed.candidates)

        controller.failOpen()

        val invalid = controller.state.value
        assertTrue(invalid.error)
        assertTrue(invalid.candidates.isEmpty())
        assertTrue(invalid.sources.isEmpty())
        assertNull(invalid.selectedSource)
        assertNull(invalid.selectedVodId)
    }

    @Test
    fun openListsPrimaryFirstThenCandidatesDeduplicated() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                videolistUrl(sourceA, "a1") to
                    detailJson(vodId = "a1", name = "源A影片", lines = listOf("A线路1" to 2)),
            ),
        )
        val controller = DetailController(
            repository = DetailRepository(api),
            speedTestRunner = noopSpeedTestRunner,
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        val candidateB = candidates().single()
        val duplicateOfPrimary = MovieSourceCandidate(
            source = sourceA,
            vodId = "a1",
            episodeCount = 99,
            title = "测试影片",
            posterUrl = null,
            year = null,
            remarks = null,
        )

        controller.open(sourceA, "a1", listOf(duplicateOfPrimary, candidateB, candidateB))

        val state = controller.state.value
        assertEquals(listOf(sourceA, sourceB), state.sources.map { it.source })
        assertEquals(listOf(true, false), state.sources.map { it.isPrimary })
        assertEquals("a1", state.sources[0].vodId)
        assertNull(state.sources[0].episodeCount)
        assertEquals("b1", state.sources[1].vodId)
        assertEquals(30, state.sources[1].episodeCount)
        assertEquals(sourceA, state.selectedSource)
        assertEquals("a1", state.selectedVodId)
        assertTrue(state.canSwitchSource)
    }

    @Test
    fun switchSourceLoadsNewDetailAndResetsLineAndEpisodeToFirst() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                videolistUrl(sourceA, "a1") to
                    detailJson(vodId = "a1", name = "源A影片", lines = listOf("A线路1" to 4, "A线路2" to 4)),
                videolistUrl(sourceB, "b1") to
                    detailJson(vodId = "b1", name = "源B影片", lines = listOf("B线路1" to 6, "B线路2" to 3)),
            ),
        )
        val controller = DetailController(
            repository = DetailRepository(api),
            speedTestRunner = noopSpeedTestRunner,
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )

        controller.open(sourceA, "a1", candidates())
        controller.selectLine(1)
        controller.selectEpisode(2)
        assertEquals(1, controller.state.value.selectedLineIndex)
        assertEquals(2, controller.state.value.selectedEpisodeIndex)

        controller.selectSource(sourceB, "b1")

        val state = controller.state.value
        assertFalse(state.loading)
        assertFalse(state.error)
        assertEquals(sourceB, state.selectedSource)
        assertEquals("b1", state.selectedVodId)
        assertEquals(sourceB, state.selectedSourceOption?.source)
        assertEquals("源B影片", state.detail?.title)
        assertEquals(listOf("B线路1", "B线路2"), state.detail?.lines?.map { it.displayName })
        assertEquals(0, state.selectedLineIndex)
        assertEquals(0, state.selectedEpisodeIndex)
        assertEquals("B线路1", state.selectedLine?.displayName)
        assertEquals(candidates(), state.candidates)
        assertEquals(listOf(sourceA, sourceB), state.sources.map { it.source })
        assertEquals(videolistUrl(sourceB, "b1"), api.fetchedUrls.last())
    }

    @Test
    fun switchFailureOnlyAffectsSelectedSourceAndSwitchBackUsesLoadedSource() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                videolistUrl(sourceA, "a1") to
                    detailJson(vodId = "a1", name = "源A影片", lines = listOf("A线路1" to 4, "A线路2" to 4)),
            ),
        )
        val controller = DetailController(
            repository = DetailRepository(api),
            speedTestRunner = noopSpeedTestRunner,
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )

        controller.open(sourceA, "a1", candidates())
        controller.selectLine(1)
        controller.selectEpisode(3)

        val fetchedBeforeB = api.fetchedUrls.size
        controller.selectSource(sourceB, "b1")

        val failed = controller.state.value
        assertFalse(failed.loading)
        assertTrue(failed.error)
        assertNull(failed.detail)
        assertEquals(sourceB, failed.selectedSource)
        assertEquals("b1", failed.selectedVodId)
        assertEquals(candidates(), failed.candidates)
        assertEquals(listOf(sourceA, sourceB), failed.sources.map { it.source })
        // 新源失败时尝试了该源的详情请求
        assertEquals(videolistUrl(sourceB, "b1"), api.fetchedUrls[fetchedBeforeB])

        val fetchedBeforeSwitchBack = api.fetchedUrls.size
        controller.selectSource(sourceA, "a1")

        val restored = controller.state.value
        assertFalse(restored.loading)
        assertFalse(restored.error)
        assertEquals(sourceA, restored.selectedSource)
        assertEquals("a1", restored.selectedVodId)
        assertEquals("源A影片", restored.detail?.title)
        assertEquals(0, restored.selectedLineIndex)
        assertEquals(0, restored.selectedEpisodeIndex)
        assertEquals(fetchedBeforeSwitchBack, api.fetchedUrls.size)
    }

    @Test
    fun retryAfterSwitchFailureRefetchesSelectedSourceAndPreservesCandidates() = runTest {
        val responses = mutableMapOf(
            videolistUrl(sourceA, "a1") to
                detailJson(vodId = "a1", name = "源A影片", lines = listOf("A线路1" to 2)),
        )
        val api = ScriptedSourceApi(responses = responses)
        val controller = DetailController(
            repository = DetailRepository(api),
            speedTestRunner = noopSpeedTestRunner,
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )

        controller.open(sourceA, "a1", candidates())
        controller.selectSource(sourceB, "b1")
        assertTrue(controller.state.value.error)

        val fetchedBeforeRetry = api.fetchedUrls.size
        responses[videolistUrl(sourceB, "b1")] =
            detailJson(vodId = "b1", name = "源B影片", lines = listOf("B线路1" to 6, "B线路2" to 3))
        controller.retry()

        val state = controller.state.value
        assertFalse(state.loading)
        assertFalse(state.error)
        assertEquals(sourceB, state.selectedSource)
        assertEquals("b1", state.selectedVodId)
        assertEquals("源B影片", state.detail?.title)
        assertEquals(0, state.selectedLineIndex)
        assertEquals(0, state.selectedEpisodeIndex)
        assertEquals(candidates(), state.candidates)
        assertEquals(listOf(sourceA, sourceB), state.sources.map { it.source })
        assertEquals(videolistUrl(sourceB, "b1"), api.fetchedUrls[fetchedBeforeRetry])
        assertTrue(api.fetchedUrls.drop(fetchedBeforeRetry).all { it.startsWith(sourceB.api) })
    }

    @Test
    fun failedPrimaryOpenStillAllowsSwitchingToCandidateSource() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                videolistUrl(sourceB, "b1") to
                    detailJson(vodId = "b1", name = "源B影片", lines = listOf("B线路1" to 6)),
            ),
        )
        val controller = DetailController(
            repository = DetailRepository(api),
            speedTestRunner = noopSpeedTestRunner,
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )

        controller.open(sourceA, "a1", candidates())
        val failed = controller.state.value
        assertTrue(failed.error)
        assertNull(failed.detail)
        assertEquals(listOf(sourceA, sourceB), failed.sources.map { it.source })

        controller.selectSource(sourceB, "b1")

        val state = controller.state.value
        assertFalse(state.loading)
        assertFalse(state.error)
        assertEquals(sourceB, state.selectedSource)
        assertEquals("源B影片", state.detail?.title)
        assertEquals(candidates(), state.candidates)
    }

    @Test
    fun withoutCandidatesOnlyPrimarySourceIsSelectable() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                videolistUrl(sourceA, "a1") to detailJson(vodId = "a1", name = "源A影片"),
            ),
        )
        val controller = DetailController(
            repository = DetailRepository(api),
            speedTestRunner = noopSpeedTestRunner,
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )

        controller.open(sourceA, "a1")

        val state = controller.state.value
        assertTrue(state.candidates.isEmpty())
        assertEquals(listOf(sourceA), state.sources.map { it.source })
        assertFalse(state.canSwitchSource)
        assertEquals(sourceA, state.selectedSource)
        assertEquals("a1", state.selectedVodId)

        val fetched = api.fetchedUrls.size
        controller.selectSource(sourceB, "b1") // 不在可用源中：忽略
        controller.selectSource(sourceA, "a1") // 当前源：无操作
        assertEquals(fetched, api.fetchedUrls.size)
        assertEquals(sourceA, controller.state.value.selectedSource)
        assertEquals("源A影片", controller.state.value.detail?.title)
    }

    @Test
    fun switchingSourceCancelsInFlightLoadAndIgnoresLateOldResponse() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                videolistUrl(sourceA, "a1") to detailJson(vodId = "a1", name = "源A影片"),
                videolistUrl(sourceB, "b1") to detailJson(vodId = "b1", name = "源B影片"),
            ),
            delaysMillis = mapOf(videolistUrl(sourceA, "a1") to 1_000L),
        )
        val controller = DetailController(
            repository = DetailRepository(api),
            speedTestRunner = noopSpeedTestRunner,
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )

        controller.open(sourceA, "a1", candidates())
        assertTrue(controller.state.value.loading)
        assertNull(controller.state.value.detail)

        controller.selectSource(sourceB, "b1")
        assertEquals(sourceB, controller.state.value.selectedSource)
        assertEquals("源B影片", controller.state.value.detail?.title)
        assertFalse(controller.state.value.loading)

        advanceTimeBy(5_000L)
        runCurrent()

        val state = controller.state.value
        assertFalse(state.loading)
        assertFalse(state.error)
        assertEquals(sourceB, state.selectedSource)
        assertEquals("b1", state.selectedVodId)
        assertEquals("源B影片", state.detail?.title)
    }

    @Test
    fun lateResponseFromReplacedRequestCannotOverwriteNewSelection() = runTest {
        val api = ManualSourceApi()
        val controller = DetailController(
            repository = DetailRepository(api),
            speedTestRunner = noopSpeedTestRunner,
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )

        controller.open(sourceA, "a1", candidates())
        val urlA = videolistUrl(sourceA, "a1")
        val urlB = videolistUrl(sourceB, "b1")
        // 进入详情即并发拉取主源与全部候选源详情
        assertEquals(setOf(urlA, urlB), api.requestedUrls.toSet())
        assertTrue(controller.state.value.loading)

        controller.selectSource(sourceB, "b1")
        api.respond(urlB, detailJson(vodId = "b1", name = "源B影片"))
        assertEquals("源B影片", controller.state.value.detail?.title)

        // 未选中的旧源请求迟到返回：只更新该源状态，不得覆盖当前选择
        api.respond(urlA, detailJson(vodId = "a1", name = "源A影片"))
        runCurrent()

        val state = controller.state.value
        assertFalse(state.loading)
        assertFalse(state.error)
        assertEquals(sourceB, state.selectedSource)
        assertEquals("b1", state.selectedVodId)
        assertEquals("源B影片", state.detail?.title)
    }

    @Test
    fun switchingLineKeepsHighlightedEpisodeByNameElseFallsBackToFirst() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                videolistUrl(sourceA, "a1") to detailJson(
                    vodId = "a1",
                    name = "多线路影片",
                    lines = listOf("线路A" to 4, "线路B" to 4, "线路C" to 1),
                ),
            ),
        )
        val controller = DetailController(
            repository = DetailRepository(api),
            speedTestRunner = noopSpeedTestRunner,
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )

        controller.open(sourceA, "a1")
        controller.selectLine(1) // 同名集"第01集"保持高亮
        assertEquals(1, controller.state.value.selectedLineIndex)
        assertEquals(0, controller.state.value.selectedEpisodeIndex)

        controller.selectEpisode(2) // 高亮"第03集"
        controller.selectLine(0) // 线路A 有同名"第03集"→保持下标 2
        assertEquals(0, controller.state.value.selectedLineIndex)
        assertEquals(2, controller.state.value.selectedEpisodeIndex)
        assertEquals("第03集", controller.state.value.selectedLine?.episodes?.get(2)?.name)

        controller.selectLine(2) // 线路C 只有"第01集"→退回第 0 集
        assertEquals(2, controller.state.value.selectedLineIndex)
        assertEquals(0, controller.state.value.selectedEpisodeIndex)

        // 越界线路下标忽略，高亮保持不变
        controller.selectLine(9)
        assertEquals(2, controller.state.value.selectedLineIndex)
        assertEquals(0, controller.state.value.selectedEpisodeIndex)
    }

    @Test
    fun openingAnotherMovieResetsSelectionAndCache() = runTest {
        val responses = mutableMapOf(
            videolistUrl(sourceA, "a1") to detailJson(vodId = "a1", name = "源A影片"),
            videolistUrl(sourceB, "b1") to detailJson(vodId = "b1", name = "源B影片"),
            videolistUrl(sourceA, "a2") to detailJson(vodId = "a2", name = "第二部影片"),
        )
        val api = ScriptedSourceApi(responses = responses)
        val controller = DetailController(
            repository = DetailRepository(api),
            speedTestRunner = noopSpeedTestRunner,
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )

        controller.open(sourceA, "a1", candidates())
        controller.selectSource(sourceB, "b1")
        assertEquals("源B影片", controller.state.value.detail?.title)

        controller.open(sourceA, "a2", candidates())

        val reopened = controller.state.value
        assertEquals(sourceA, reopened.selectedSource)
        assertEquals("a2", reopened.selectedVodId)
        assertEquals("第二部影片", reopened.detail?.title)
        assertEquals(0, reopened.selectedLineIndex)

        // 缓存随新影片清空；新影片 open 时已重新拉取全部候选源详情（含源B）
        val fetchesOfB = api.fetchedUrls.count { it == videolistUrl(sourceB, "b1") }
        assertEquals(2, fetchesOfB)
        controller.selectSource(sourceB, "b1")
        assertEquals(fetchesOfB, api.fetchedUrls.count { it == videolistUrl(sourceB, "b1") })
        assertEquals("源B影片", controller.state.value.detail?.title)
    }
}

/**
 * 非协作取消的 [SourceApi]：请求挂起在裸 [suspendCoroutine] 上，由测试显式放行响应，
 * 用于验证即使旧请求在取消后仍返回，控制器也不会让它覆盖新选择。
 */
private class ManualSourceApi : SourceApi {
    private val continuations = mutableMapOf<String, Continuation<String>>()
    val requestedUrls = mutableListOf<String>()

    override suspend fun fetch(url: String): String {
        requestedUrls += url
        return suspendCoroutine { continuation ->
            continuations[url] = continuation
        }
    }

    fun respond(url: String, body: String) {
        continuations.remove(url)?.resume(body)
    }
}
