package com.github.shirorikka.takanashi.data.search

import com.github.shirorikka.takanashi.data.config.PlaySource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 跨源聚合（issue #22）纯函数测试：聚合键规整（见 `docs/specs/cms-source-handling.md` §1.7
 * 与 `GLOSSARY.md`「规整片名」：全角转半角、ASCII 小写、删全部空白与显式标点闭集）、
 * 缺失年份只按片名、多源合并字段与最大集数、默认源选择（含并列按配置顺序）、
 * 按源过滤与点击目标。
 */
class SearchAggregationTest {

    private val sourceA = PlaySource(ruleId = "https://a.example/api.php/provide/vod", name = "源A", api = "https://a.example/api.php/provide/vod")
    private val sourceB = PlaySource(ruleId = "https://b.example/api.php/provide/vod", name = "源B", api = "https://b.example/api.php/provide/vod")
    private val sourceC = PlaySource(ruleId = "https://c.example/api.php/provide/vod", name = "源C", api = "https://c.example/api.php/provide/vod")

    private val configuredOrder = listOf(sourceA, sourceB, sourceC)

    private fun movie(
        title: String,
        year: String? = null,
        posterUrl: String? = null,
        remarks: String? = null,
        episodeCount: Int = 1,
        vodId: String = "",
    ) = SearchMovie(
        title = title,
        posterUrl = posterUrl,
        vodId = vodId,
        year = year,
        remarks = remarks,
        episodeCount = episodeCount,
    )

    private fun ok(source: PlaySource, vararg movies: SearchMovie) =
        SourceSearchResult(source = source, movies = movies.toList())

    /** 必须合并（`docs/specs/cms-source-handling.md` §1.7 表 1，14 组）。 */
    private val mustMergeGroups: List<Pair<List<String>, String>> = listOf(
        listOf("进击的巨人·最终季", "进击的巨人 最终季", "进击的巨人：最终季", "进击的巨人最终季") to "进击的巨人最终季",
        listOf("「凡人」修仙传", "（凡人）修仙传", "《凡人》修仙传", "凡人修仙传") to "凡人修仙传",
        listOf("Spider Man", "Spider-Man", "SpiderMan", "ＳＰＩＤＥＲ－ＭＡＮ") to "spiderman",
        listOf("谍影 重启", "谍影重启") to "谍影重启",
        listOf("Re:Zero", "ReZero", "Re：Zero") to "rezero",
        listOf("Dr. STONE", "Dr.STONE", "Ｄｒ．ＳＴＯＮＥ") to "drstone",
        listOf("流浪地球 2", "流浪地球2") to "流浪地球2",
        listOf("A & B", "A&B") to "a&b",
        listOf("1／2", "1/2") to "1/2",
        listOf("Movie （２０２４）") to "movie2024",
        listOf("  ＡＢＣ　１２３  ") to "abc123",
        listOf("  电影   名  ") to "电影名",
        listOf("Pokémon") to "pokémon",
        listOf("第1季", "第 1 季") to "第1季",
    )

    /** 必须不合并（§1.7 表 2，12 组）：同组两侧规整结果不同。 */
    private val mustNotMergeGroups: List<Pair<List<String>, List<String>>> = listOf(
        listOf("流浪地球", "流浪地球2") to listOf("流浪地球", "流浪地球2"),
        listOf("1/2", "12") to listOf("1/2", "12"),
        listOf("A&B", "AB") to listOf("a&b", "ab"),
        listOf("C#", "C") to listOf("c#", "c"),
        listOf("100%", "100") to listOf("100%", "100"),
        listOf("x+y", "xy") to listOf("x+y", "xy"),
        listOf("Don't", "Dont") to listOf("don't", "dont"),
        listOf("进击的巨人", "进击的巨人最终季") to listOf("进击的巨人", "进击的巨人最终季"),
        listOf("名侦探柯南", "名侦探柯南 剧场版") to listOf("名侦探柯南", "名侦探柯南剧场版"),
        listOf("第2季", "Season 2") to listOf("第2季", "season2"),
        listOf("第2季", "第二季") to listOf("第2季", "第二季"),
        listOf("龙珠", "龍珠") to listOf("龙珠", "龍珠"),
        listOf("某片 国语", "某片 粤语") to listOf("某片国语", "某片粤语"),
    )

    @Test
    fun normalizeTitleFollowsSpecStepOrderAndKeepsUnlistedSymbols() {
        // 四步：全角转半角 → ASCII 小写 → 删全部空白 → 删显式标点闭集
        assertEquals("进击的巨人最终季", SearchAggregation.normalizeTitle("进击的巨人·最终季"))
        assertEquals("电影名", SearchAggregation.normalizeTitle("  电影   名  "))
        assertEquals("电影名", SearchAggregation.normalizeTitle("电影\u3000\u3000名"))
        assertEquals("abc123", SearchAggregation.normalizeTitle("  ＡＢＣ　１２３  "))
        assertEquals("movie2024", SearchAggregation.normalizeTitle("Movie （２０２４）"))
        assertEquals("pokémon", SearchAggregation.normalizeTitle("Pokémon"))
        // 未列入的符号 / + & # % * ' " … 一律保留，不按 Unicode 标点类别通杀
        assertEquals("1/2", SearchAggregation.normalizeTitle("1／2"))
        assertEquals("a&b", SearchAggregation.normalizeTitle("A & B"))
        assertEquals("c#", SearchAggregation.normalizeTitle("C#"))
        assertEquals("100%", SearchAggregation.normalizeTitle("100%"))
        assertEquals("x+y", SearchAggregation.normalizeTitle("x+y"))
        assertEquals("don't", SearchAggregation.normalizeTitle("Don't"))
        assertEquals("等…", SearchAggregation.normalizeTitle("等 …"))
        // 全角标点与中文标点（toHalfWidth 不转换的那些）按原字符删
        assertEquals("凡人修仙传", SearchAggregation.normalizeTitle("「凡人」修仙传"))
        assertEquals("凡人修仙传", SearchAggregation.normalizeTitle("《凡人》修仙传"))
        assertEquals("abc", SearchAggregation.normalizeTitle("a—b–c"))
        // 纯空白/纯标点标题规整为空串
        assertEquals("", SearchAggregation.normalizeTitle("？！"))
        assertEquals("", SearchAggregation.normalizeTitle("  \t\n "))
    }

    @Test
    fun mustMergeTableGroupsNormalizeToSameResultAndAggregateIntoSingleCard() {
        mustMergeGroups.forEach { (inputs, expected) ->
            inputs.forEach { input ->
                assertEquals("input=$input", expected, SearchAggregation.normalizeTitle(input))
            }
            // 同一年份时聚成一张卡片（不同源给出不同写法）
            val groups = inputs.mapIndexed { index, input ->
                val source = PlaySource(
                    ruleId = "https://s$index.example/api.php/provide/vod",
                    name = "源$index",
                    api = "https://s$index.example/api.php/provide/vod",
                )
                ok(source, movie(title = input, year = "2024", vodId = "id-$index"))
            }
            val cards = SearchAggregation.aggregate(groups, groups.map { it.source })
            assertEquals("inputs=$inputs", 1, cards.size)
            assertEquals("inputs=$inputs", inputs.size, cards.single().sourceCount)
        }
    }

    @Test
    fun mustNotMergeTableGroupsStayDistinctAndNeverShareACard() {
        mustNotMergeGroups.forEach { (inputs, expected) ->
            inputs.forEachIndexed { index, input ->
                assertEquals("input=$input", expected[index], SearchAggregation.normalizeTitle(input))
            }
            val groups = inputs.mapIndexed { index, input ->
                val source = PlaySource(
                    ruleId = "https://n$index.example/api.php/provide/vod",
                    name = "源$index",
                    api = "https://n$index.example/api.php/provide/vod",
                )
                ok(source, movie(title = input, year = "2024", vodId = "id-$index"))
            }
            val cards = SearchAggregation.aggregate(groups, groups.map { it.source })
            assertEquals("inputs=$inputs", 2, cards.size)
            cards.forEach { card -> assertEquals(1, card.sourceCount) }
            assertNotEquals(
                SearchAggregation.aggregationKey(inputs[0], "2024"),
                SearchAggregation.aggregationKey(inputs[1], "2024"),
            )
        }
    }

    @Test
    fun knownAcceptableCollisionsAreLockedIn() {
        assertEquals(SearchAggregation.normalizeTitle("A1"), SearchAggregation.normalizeTitle("A-1"))
        assertEquals("a1", SearchAggregation.normalizeTitle("A-1"))
        assertEquals(SearchAggregation.normalizeTitle("xy"), SearchAggregation.normalizeTitle("x_y"))
        assertEquals("xy", SearchAggregation.normalizeTitle("x_y"))
        assertEquals(SearchAggregation.normalizeTitle("12"), SearchAggregation.normalizeTitle("1 2"))
        assertEquals("12", SearchAggregation.normalizeTitle("1 2"))
    }

    @Test
    fun keyLevelSamplesKeepYearInKeyAndDropEmptyNormalizedTitles() {
        // 同规整片名 + 不同年份 → 不同聚合键
        assertNotEquals(
            SearchAggregation.aggregationKey("影片", "2024"),
            SearchAggregation.aggregationKey("影片", "2025"),
        )
        // 纯标点片名 → 规整为空 → 聚合直接丢弃该条目（不参与任何卡片）
        val cards = SearchAggregation.aggregate(
            groups = listOf(
                ok(sourceA, movie(title = "？！", year = "2024", vodId = "a1")),
                ok(sourceB, movie(title = "影片", year = "2024", vodId = "b1")),
            ),
            sourceOrder = configuredOrder,
        )
        assertEquals(1, cards.size)
        assertEquals("影片", cards.single().title)
        assertEquals(1, cards.single().sourceCount)
    }

    @Test
    fun aggregationKeyUsesNormalizedTitleAndYearAndTitleOnlyWhenYearMissing() {
        assertEquals(
            SearchAggregation.aggregationKey("  Movie  Name ", "2024"),
            SearchAggregation.aggregationKey("ＭＯＶＩＥ　name", "２０２４"),
        )
        assertEquals(
            SearchAggregation.aggregationKey("电影", null),
            SearchAggregation.aggregationKey("  电影 ", "  "),
        )
        // 同年份不同片名、同片名不同年份、同片名有年份与无年份都不是同一聚合键
        assertNotEquals(
            SearchAggregation.aggregationKey("电影", "2024"),
            SearchAggregation.aggregationKey("电影", "2025"),
        )
        assertNotEquals(
            SearchAggregation.aggregationKey("电影A", "2024"),
            SearchAggregation.aggregationKey("电影B", "2024"),
        )
        assertNotEquals(
            SearchAggregation.aggregationKey("电影", "2024"),
            SearchAggregation.aggregationKey("电影", null),
        )
    }

    @Test
    fun sameMovieFromMultipleSourcesBecomesOneCardWithMergedFieldsAndMaxEpisodeCount() {
        val fromA = movie(
            title = "凡人修仙传",
            year = "2020",
            posterUrl = "https://a.example/fanren.jpg",
            remarks = "更新至100集",
            episodeCount = 100,
            vodId = "11",
        )
        val fromB = movie(
            title = "凡人修仙传",
            year = "2020",
            posterUrl = "https://b.example/fanren.jpg",
            remarks = "更新至120集",
            episodeCount = 120,
            vodId = "22",
        )
        val fromC = movie(
            title = "凡人修仙传",
            year = "2020",
            posterUrl = null,
            remarks = null,
            episodeCount = 90,
            vodId = "33",
        )

        // 快照按完成先后到达（C、B、A），配置顺序是 A、B、C
        val cards = SearchAggregation.aggregate(
            groups = listOf(ok(sourceC, fromC), ok(sourceB, fromB), ok(sourceA, fromA)),
            sourceOrder = configuredOrder,
        )

        val card = cards.single()
        assertEquals(SearchAggregation.aggregationKey("凡人修仙传", "2020"), card.key)
        assertEquals("凡人修仙传", card.title)
        // 合并字段优先取配置顺序靠前的源的非空值
        assertEquals("https://a.example/fanren.jpg", card.posterUrl)
        assertEquals("2020", card.year)
        assertEquals("更新至100集", card.remarks)
        // 最大集数来自集数最多的源
        assertEquals(120, card.episodeCount)
        assertEquals(3, card.sourceCount)
        assertEquals(listOf(sourceA, sourceB, sourceC), card.sources.map { it.source })
    }

    @Test
    fun missingFieldsFallThroughToLaterSourcesInConfiguredOrder() {
        val fromA = movie(
            title = " 影片 ",
            posterUrl = null,
            remarks = null,
            episodeCount = 5,
            vodId = "a1",
        )
        val fromB = movie(
            title = "影片",
            posterUrl = "  ",
            remarks = " ",
            episodeCount = 6,
            vodId = "b1",
        )
        val fromC = movie(
            title = "影片",
            posterUrl = "https://c.example/poster.jpg",
            remarks = "更新至6集",
            episodeCount = 6,
            vodId = "c1",
        )

        val card = SearchAggregation.aggregate(
            groups = listOf(ok(sourceA, fromA), ok(sourceB, fromB), ok(sourceC, fromC)),
            sourceOrder = configuredOrder,
        ).single()

        assertEquals("影片", card.title)
        assertEquals("https://c.example/poster.jpg", card.posterUrl)
        assertEquals("更新至6集", card.remarks)
        assertNull(card.year)
        assertEquals(3, card.sourceCount)
    }

    @Test
    fun yearlessEntryMergesIntoYearCardOfSameTitleAndDifferentYearsStaySeparate() {
        val cards = SearchAggregation.aggregate(
            groups = listOf(
                ok(
                    sourceA,
                    movie(title = "电影", year = null, vodId = "a1"),
                    movie(title = "电影", year = "2024", vodId = "a2"),
                    movie(title = "ＭＯＶＩＥ", year = "2024", vodId = "a3"),
                ),
                ok(
                    sourceB,
                    movie(title = " movie ", year = "2024", vodId = "b1"),
                    movie(title = "其他片", year = null, vodId = "b2"),
                ),
            ),
            sourceOrder = configuredOrder,
        )

        // “电影”无年份条目与“电影”2024 同源，并列集数优先有年份条目，不额外成卡；
        // “其他片”没有任何年份条目，单独成无年份卡
        assertEquals(3, cards.size)
        assertEquals(listOf("电影", "ＭＯＶＩＥ", "其他片"), cards.map { it.title })
        assertEquals(listOf("2024", "2024", null), cards.map { it.year })
        assertEquals(listOf(1, 2, 1), cards.map { it.sourceCount })
        assertEquals("a2", cards[0].sources.single().movie.vodId)
        assertEquals(
            SearchAggregation.aggregationKey("movie", "2024"),
            cards[1].key,
        )
    }

    @Test
    fun yearlessEntryFromAnotherSourceJoinsYearCardsAndIsDuplicatedAcrossYears() {
        val cards = SearchAggregation.aggregate(
            groups = listOf(
                ok(
                    sourceA,
                    movie(title = "影片", year = "2024", episodeCount = 10, vodId = "a24"),
                    movie(title = "影片", year = "2025", episodeCount = 12, vodId = "a25"),
                ),
                ok(
                    sourceB,
                    movie(title = "影片", year = null, episodeCount = 8, remarks = "无年份源", vodId = "b0"),
                ),
            ),
            sourceOrder = configuredOrder,
        )

        // 无年份条目并入每一张有年份卡，并补齐备注
        assertEquals(
            listOf("2024", "2025"),
            cards.map { it.year },
        )
        assertEquals(listOf(10, 12), cards.map { it.episodeCount })
        cards.forEach { card ->
            assertEquals(2, card.sourceCount)
            assertEquals(listOf(sourceA, sourceB), card.sources.map { it.source })
            assertEquals("无年份源", card.remarks)
        }
        // 卡片按源配置顺序合并字段：A 有年份条目优先
        assertEquals(listOf("2024", "2025"), cards.map { it.sources.first().movie.year })
    }

    @Test
    fun yearlessSourceCollidingWithYearEntryKeepsHigherEpisodeCount() {
        val cards = SearchAggregation.aggregate(
            groups = listOf(
                ok(sourceA, movie(title = "影片", year = "2024", episodeCount = 5, vodId = "a-year")),
                ok(sourceB, movie(title = "影片", year = null, episodeCount = 20, vodId = "b-yearless")),
                // 同源 B 同时给出年份条目且集数更高：同卡该源只留一条
                ok(sourceB, movie(title = "影片", year = "2024", episodeCount = 30, vodId = "b-year")),
            ),
            sourceOrder = configuredOrder,
        )

        val card = cards.single()
        assertEquals(2, card.sourceCount)
        assertEquals(listOf(sourceA, sourceB), card.sources.map { it.source })
        assertEquals("b-year", card.sources[1].movie.vodId)
        assertEquals(30, card.episodeCount)
    }

    @Test
    fun posterCandidatesListDistinctNonBlankPostersInConfiguredOrder() {
        val card = SearchAggregation.aggregate(
            groups = listOf(
                ok(
                    sourceA,
                    movie(title = "影片", year = "2024", posterUrl = "https://a.example/p.jpg", vodId = "a1"),
                ),
                ok(
                    sourceB,
                    movie(title = "影片", year = "2024", posterUrl = "https://b.example/p.jpg", vodId = "b1"),
                ),
                ok(
                    sourceC,
                    movie(title = "影片", year = "2024", posterUrl = "  ", vodId = "c1"),
                ),
            ),
            sourceOrder = configuredOrder,
        ).single()

        assertEquals("https://a.example/p.jpg", card.posterUrl)
        assertEquals(
            listOf("https://a.example/p.jpg", "https://b.example/p.jpg"),
            card.posterCandidates,
        )
    }

    @Test
    fun failedSourcesAreIgnoredInAggregation() {
        val cards = SearchAggregation.aggregate(
            groups = listOf(
                SourceSearchResult.failed(sourceA, SourceFailureReason.Timeout),
                ok(sourceB, movie(title = "影片", year = "2024", episodeCount = 8, vodId = "b1")),
                SourceSearchResult.failed(sourceC, SourceFailureReason.HttpError),
            ),
            sourceOrder = configuredOrder,
        )

        val card = cards.single()
        assertEquals(1, card.sourceCount)
        assertEquals(sourceB, card.defaultSource)
        assertEquals(8, card.episodeCount)
    }

    @Test
    fun duplicateEntriesForSameMovieWithinOneSourceCountOnceWithLargerEpisodeCount() {
        val cards = SearchAggregation.aggregate(
            groups = listOf(
                ok(
                    sourceA,
                    movie(title = "电影", year = "2024", episodeCount = 10, vodId = "a1"),
                    movie(title = "电影", year = "2024", episodeCount = 20, vodId = "a2"),
                ),
                ok(sourceB, movie(title = "电影", year = "2024", episodeCount = 5, vodId = "b1")),
            ),
            sourceOrder = configuredOrder,
        )

        val card = cards.single()
        assertEquals(2, card.sourceCount)
        assertEquals(listOf(sourceA, sourceB), card.sources.map { it.source })
        assertEquals(20, card.episodeCount)
        assertEquals("a2", card.sources.first().movie.vodId)
    }

    @Test
    fun defaultSourceIsTheSourceWithMostEpisodesNotTheFirstConfigured() {
        val cards = SearchAggregation.aggregate(
            groups = listOf(
                ok(
                    sourceA,
                    movie(
                        title = "影片",
                        year = "2024",
                        posterUrl = "https://a.example/p.jpg",
                        remarks = "更新至12集",
                        episodeCount = 12,
                        vodId = "a1",
                    ),
                ),
                ok(
                    sourceB,
                    movie(
                        title = "影片",
                        year = "2024",
                        posterUrl = "https://b.example/p.jpg",
                        remarks = "更新至30集",
                        episodeCount = 30,
                        vodId = "b1",
                    ),
                ),
            ),
            sourceOrder = configuredOrder,
        )

        val card = cards.single()
        assertEquals(sourceB, card.defaultSource)
        assertEquals("b1", card.defaultEntry.movie.vodId)
        assertEquals(sourceB, card.openEntry().source)
        // 合并字段仍优先配置顺序靠前的源（A），与默认源选择无关
        assertEquals("https://a.example/p.jpg", card.posterUrl)
        assertEquals("更新至12集", card.remarks)
        assertEquals(30, card.episodeCount)
    }

    @Test
    fun defaultSourceTieGoesToEarlierConfiguredSourceRegardlessOfArrivalOrder() {
        val fromA = movie(title = "影片", episodeCount = 20, vodId = "a1")
        val fromB = movie(title = "影片", episodeCount = 20, vodId = "b1")

        // 快照里 B 先到、A 后到，但配置顺序 A 在前：并列取 A
        val card = SearchAggregation.aggregate(
            groups = listOf(ok(sourceB, fromB), ok(sourceA, fromA)),
            sourceOrder = configuredOrder,
        ).single()
        assertEquals(sourceA, card.defaultSource)
        assertEquals("a1", card.defaultEntry.movie.vodId)

        // 配置顺序反转（B 在前）：并列取 B
        val reversed = SearchAggregation.aggregate(
            groups = listOf(ok(sourceA, fromA), ok(sourceB, fromB)),
            sourceOrder = listOf(sourceC, sourceB, sourceA),
        ).single()
        assertEquals(sourceB, reversed.defaultSource)
        assertEquals("b1", reversed.defaultEntry.movie.vodId)
    }

    @Test
    fun sourceFilterKeepsOnlyCardsContainingThatSourceWithMergedDataIntact() {
        val sharedFromA = movie(title = "共同片", year = "2024", episodeCount = 10, vodId = "a-shared")
        val sharedFromB = movie(title = "共同片", year = "2024", episodeCount = 25, vodId = "b-shared")
        val onlyA = movie(title = "A独有", year = "2023", episodeCount = 8, vodId = "a-only")
        val onlyB = movie(title = "B独有", year = "2022", episodeCount = 6, vodId = "b-only")
        val groups = listOf(ok(sourceA, sharedFromA, onlyA), ok(sourceB, sharedFromB, onlyB))

        val all = SearchAggregation.aggregate(groups, configuredOrder)
        assertEquals(listOf("共同片", "A独有", "B独有"), all.map { it.title })

        val filteredToB = SearchAggregation.aggregate(groups, configuredOrder, sourceFilter = sourceB)
        assertEquals(listOf("共同片", "B独有"), filteredToB.map { it.title })
        // 过滤后卡片仍是完整合并结果：仍计两个源、最大集数与合并字段不变
        val shared = filteredToB.first()
        assertEquals(2, shared.sourceCount)
        assertEquals(25, shared.episodeCount)
        assertEquals(sourceB, shared.defaultSource)
        // 过滤到 B 时按 B 的条目进入详情
        assertEquals("b-shared", shared.openEntry(sourceB).movie.vodId)

        val filteredToA = SearchAggregation.aggregate(groups, configuredOrder, sourceFilter = sourceA)
        assertEquals(listOf("共同片", "A独有"), filteredToA.map { it.title })
        assertEquals("a-shared", filteredToA.first().openEntry(sourceA).movie.vodId)

        // 过滤到本次没有任何结果的源：没有卡片
        assertTrue(SearchAggregation.aggregate(groups, configuredOrder, sourceFilter = sourceC).isEmpty())
    }

    @Test
    fun openTargetUsesFilteredSourceAndCarriesOtherUsableSourcesAsCandidates() {
        val fromA = movie(
            title = "影片",
            year = "2024",
            posterUrl = "https://a.example/p.jpg",
            remarks = "更新至10集",
            episodeCount = 10,
            vodId = "a1",
        )
        val fromB = movie(
            title = "影片",
            year = "2024",
            posterUrl = "https://b.example/p.jpg",
            remarks = "更新至30集",
            episodeCount = 30,
            vodId = "b1",
        )
        // 缺 vod_id 的源无法进入详情，不能成为可切换候选
        val fromC = movie(title = "影片", year = "2024", episodeCount = 20, vodId = "")
        val card = SearchAggregation.aggregate(
            groups = listOf(ok(sourceA, fromA), ok(sourceB, fromB), ok(sourceC, fromC)),
            sourceOrder = configuredOrder,
        ).single()

        // 未过滤：默认最大集数源 B 为主源，其余可用源按配置顺序作为候选
        val defaultTarget = card.openTarget()
        assertEquals(sourceB, defaultTarget.entry.source)
        assertEquals("b1", defaultTarget.entry.movie.vodId)
        val candidateA = defaultTarget.candidates.single()
        assertEquals(sourceA, candidateA.source)
        assertEquals("a1", candidateA.vodId)
        assertEquals(10, candidateA.episodeCount)
        assertEquals("影片", candidateA.title)
        assertEquals("https://a.example/p.jpg", candidateA.posterUrl)
        assertEquals("2024", candidateA.year)
        assertEquals("更新至10集", candidateA.remarks)

        // 过滤到 A：主源改为 A 的条目，候选为其余可用源（B；C 缺 vodId 仍不列入）
        val filteredTarget = card.openTarget(sourceA)
        assertEquals(sourceA, filteredTarget.entry.source)
        assertEquals("a1", filteredTarget.entry.movie.vodId)
        assertEquals(listOf("b1"), filteredTarget.candidates.map { it.vodId })

        // openEntry 对不在本卡片中的过滤源回退默认条目
        val unrelated = PlaySource(ruleId = "https://d.example/api.php/provide/vod", name = "源D", api = "https://d.example/api.php/provide/vod")
        assertEquals(sourceB, card.openEntry(unrelated).source)
        assertEquals(sourceB, card.openEntry(null).source)
        // 过滤源条目缺少 vod_id 时退回默认源（只在有 vod_id 的条目中选）
        assertEquals(sourceB, card.openEntry(sourceC).source)
    }
}
