package com.github.shirorikka.takanashi.ui.detail

import com.github.shirorikka.takanashi.data.config.PlaySource
import com.github.shirorikka.takanashi.data.detail.DetailRepository
import com.github.shirorikka.takanashi.data.source.ScriptedSourceApi
import com.github.shirorikka.takanashi.data.speed.FakeSpeedProbeClient
import com.github.shirorikka.takanashi.data.speed.LineSpeedTestRunner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailControllerPolicyTest {

    private val source = PlaySource(
        ruleId = "rule-a",
        name = "源A",
        api = "https://a.example.test/api.php/provide/vod",
    )
    private val noopSpeedTestRunner = LineSpeedTestRunner(FakeSpeedProbeClient())

    private fun detailJson(
        lines: String = "线路一\$\$\$线路二",
        playUrl: String = "第1集\$https://x.example.test/share/1###第1集\$https://x.example.test/2.m3u8",
        pic: String? = "https://img.example.test/detail.jpg",
    ): String = buildString {
        append("""{"code":1,"list":[{"vod_id":"42","vod_name":"影片","vod_pic":${
            if (pic == null) "null" else "\"$pic\""
        },"vod_play_from":"$lines","vod_play_url":"$playUrl"}]}""")
    }

    @Test
    fun defaultLineSkipsShareOnlyFirstLineAndSelectsItsEpisodeZero() = runTest {
        val url = "${source.api}?ac=videolist&ids=42"
        val repo = DetailRepository(
            ScriptedSourceApi(mapOf(url to detailJson())),
        )
        val controller = DetailController(
            repository = repo,
            speedTestRunner = noopSpeedTestRunner,
            scope = CoroutineScope(UnconfinedTestDispatcher()),
        )
        controller.open(source, "42")
        val state = controller.state.value
        assertEquals(1, state.selectedLineIndex)
        assertEquals(0, state.selectedEpisodeIndex)
        assertEquals("线路二", state.selectedLine?.displayName)
    }

    @Test
    fun mergedSameUrlLinesDisplayAliasesSelectRepresentativeAndCountUnplayableAfterMerge() = runTest {
        val url = "${source.api}?ac=videolist&ids=42"
        val repo = DetailRepository(
            ScriptedSourceApi(
                mapOf(
                    url to detailJson(
                        lines = "hhyun\$\$\$hhm3u8\$\$\$other\$\$\$shareA\$\$\$shareB",
                        playUrl = "第1集\$https://v.example/play/a1#第2集\$https://v.example/play/a2" +
                            "\$\$\$第1集\$https://v.example/play/a1/index.m3u8#第2集\$https://v.example/play/a2/index.m3u8" +
                            "\$\$\$第1集\$https://o.example/1.m3u8" +
                            "\$\$\$第1集\$https://s.example/share/1#第2集\$https://s.example/share/2" +
                            "\$\$\$第1集\$https://s.example/share/1#第2集\$https://s.example/share/2",
                    ),
                ),
            ),
        )
        val controller = DetailController(
            repository = repo,
            speedTestRunner = noopSpeedTestRunner,
            scope = CoroutineScope(UnconfinedTestDispatcher()),
        )
        controller.open(source, "42")

        val state = controller.state.value
        assertEquals(listOf("hhyun|hhm3u8", "other"), state.playableLines.map { it.line.displayName })
        assertEquals(listOf("shareA|shareB"), state.unplayableLines.map { it.line.displayName })
        assertEquals("源A · hhyun|hhm3u8", state.playableLines.first().displayName)
        assertEquals(0, state.selectedLineIndex)
        assertEquals("hhyun|hhm3u8", state.selectedLine?.displayName)
        assertEquals(listOf("第1集", "第2集"), state.selectedLine?.episodes?.map { it.name })
        assertEquals(
            listOf("https://v.example/play/a1", "https://v.example/play/a2"),
            state.selectedLine?.episodes?.map { it.url },
        )

        // 点选另一条线路后再点选合并行：选中代表线路下标与代表线路集列表
        controller.selectLine(1)
        assertEquals("other", controller.state.value.selectedLine?.displayName)
        controller.selectLine(state.sources.single(), 0)
        assertEquals(0, controller.state.value.selectedLineIndex)
        assertEquals("hhyun|hhm3u8", controller.state.value.selectedLine?.displayName)
        assertEquals(listOf("第1集", "第2集"), controller.state.value.selectedLine?.episodes?.map { it.name })
    }

    @Test
    fun posterCandidatesCombineDetailPosterWithCardCandidatesAndSurviveSourceSwitch() = runTest {
        val sourceB = PlaySource(ruleId = "rule-b", name = "源B", api = "https://b.example.test/api.php/provide/vod")
        val map = mapOf(
            "${source.api}?ac=videolist&ids=42" to detailJson(pic = "https://img.example.test/detail.jpg"),
            "${sourceB.api}?ac=videolist&ids=99" to detailJson(pic = null),
        )
        val repo = DetailRepository(ScriptedSourceApi(map))
        val controller = DetailController(
            repository = repo,
            speedTestRunner = noopSpeedTestRunner,
            scope = CoroutineScope(UnconfinedTestDispatcher()),
        )
        val candidates = listOf(
            com.github.shirorikka.takanashi.data.search.MovieSourceCandidate(
                source = sourceB,
                vodId = "99",
                episodeCount = 3,
                title = "影片",
                posterUrl = "https://img.example.test/card-b.jpg",
                year = "2024",
                remarks = null,
            ),
        )
        controller.open(
            source = source,
            movieId = "42",
            candidates = candidates,
            posterCandidates = listOf("https://img.example.test/card-a.jpg", "https://img.example.test/detail.jpg"),
        )
        assertEquals(
            listOf(
                "https://img.example.test/detail.jpg",
                "https://img.example.test/card-a.jpg",
            ),
            controller.state.value.effectivePosterCandidates,
        )

        controller.selectSource(sourceB, "99")
        val switched = controller.state.value
        assertEquals(sourceB, switched.selectedSource)
        // 详情封面缺失时直接使用卡片候选，且切源不清空
        assertEquals(
            listOf("https://img.example.test/card-a.jpg", "https://img.example.test/detail.jpg"),
            switched.effectivePosterCandidates,
        )

        // 新开影片重置候选
        controller.open(source, "42")
        assertTrue(controller.state.value.posterCandidates.isEmpty())
        assertEquals(listOf("https://img.example.test/detail.jpg"), controller.state.value.effectivePosterCandidates)
    }

    @Test
    fun sourceIdentityIsRuleIdSoApiChangeDoesNotLoseCache() = runTest {
        val updatedSource = source.copy(api = "https://new-a.example.test/api.php/provide/vod")
        val map = mapOf(
            "${source.api}?ac=videolist&ids=42" to detailJson(),
            "${updatedSource.api}?ac=videolist&ids=99" to detailJson(pic = null),
        )
        val repo = DetailRepository(ScriptedSourceApi(map))
        val controller = DetailController(
            repository = repo,
            speedTestRunner = noopSpeedTestRunner,
            scope = CoroutineScope(UnconfinedTestDispatcher()),
        )
        controller.open(source, "42")
        assertFalse(controller.state.value.error)
        // 同一 ruleId 但 API 变化：视为同一源身份，候选匹配与缓存不依赖 API
        controller.open(updatedSource, "99")
        assertEquals("rule-a", controller.state.value.selectedSource?.ruleId)
        assertEquals("99", controller.state.value.selectedVodId)
    }
}
