package com.github.shirorikka.takanashi.ui.search

import com.github.shirorikka.takanashi.data.config.PlaySource
import com.github.shirorikka.takanashi.data.search.SearchControllerTestSupport
import com.github.shirorikka.takanashi.data.search.SearchRepository
import com.github.shirorikka.takanashi.data.source.SourceApi
import com.github.shirorikka.takanashi.data.user.FakeSharedPreferences
import com.github.shirorikka.takanashi.data.user.InMemoryUserDataStore
import com.github.shirorikka.takanashi.data.user.SharedPrefsUserDataStore
import com.github.shirorikka.takanashi.data.user.UserData
import com.github.shirorikka.takanashi.data.user.UserDataStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [SearchController] 相关性排序与精确匹配开关测试（issue #23）：
 * 开关默认开启并过滤不相关条目、关闭后原被过滤条目重新出现、选择持久化并在重启后保留、
 * 启动读取与用户选择竞态不覆盖新选择、重复搜索沿用同一开关与最新关键词、结果按相关性排序。
 */
class SearchControllerExactMatchTest {

    private val sourceA = PlaySource(ruleId = "https://a.example/api.php/provide/vod", name = "源A", api = "https://a.example/api.php/provide/vod")
    private val sourceB = PlaySource(ruleId = "https://b.example/api.php/provide/vod", name = "源B", api = "https://b.example/api.php/provide/vod")

    private fun movieJson(title: String, year: String): String =
        """{"vod_name":"$title","vod_id":"id-$title","vod_year":"$year","vod_play_from":"m3u8","vod_play_url":"第01集${'$'}https://cdn.example/$title.m3u8"}"""

    private fun page(vararg items: String): String =
        """{"code":1,"list":[${items.joinToString(",")}]}"""

    private fun TestScope.controller(
        api: SourceApi,
        store: UserDataStore = InMemoryUserDataStore(),
        sources: List<PlaySource> = listOf(sourceA),
        dispatcher: CoroutineDispatcher = UnconfinedTestDispatcher(testScheduler),
    ): SearchController = SearchController(
        repository = SearchRepository(api),
        sourcesProvider = { sources },
        scope = CoroutineScope(backgroundScope.coroutineContext + dispatcher),
        userDataStore = store,
        currentYearProvider = { 2026 },
    )

    @Test
    fun exactMatchIsOnByDefaultAndFiltersUnrelatedCards() = runTest {
        val api = SearchControllerTestSupport.SwitchableSourceApi(listOf(sourceA))
        api.respondRaw(
            sourceA,
            page(
                movieJson("其他影片", "2026"),
                movieJson("凡人修仙传", "2020"),
                movieJson("新凡人修仙传", "2024"),
            ),
        )
        val controller = controller(api)

        controller.search("凡人修仙传")

        val state = controller.state.value
        assertTrue(state.exactMatchEnabled)
        assertEquals("凡人修仙传", state.keyword)
        // 聚合结果本身不受精确匹配影响（仍含全部 3 张卡片）
        assertEquals(3, state.aggregatedMovies.size)
        // 默认精确匹配：只保留规整片名包含规整查询的卡片，并按相关性排序
        assertEquals(listOf("凡人修仙传", "新凡人修仙传"), state.visibleMovies.map { it.title })
    }

    @Test
    fun turningExactMatchOffRevealsFilteredCardsImmediatelyAndPersists() = runTest {
        val api = SearchControllerTestSupport.SwitchableSourceApi(listOf(sourceA))
        api.respondRaw(
            sourceA,
            page(
                movieJson("其他影片", "2026"),
                movieJson("凡人修仙传", "2020"),
            ),
        )
        val store = InMemoryUserDataStore()
        val controller = controller(api, store = store)
        controller.search("凡人修仙传")
        assertEquals(listOf("凡人修仙传"), controller.state.value.visibleMovies.map { it.title })
        assertTrue(store.read().exactMatchEnabled)

        controller.setExactMatchEnabled(false)

        val off = controller.state.value
        assertFalse(off.exactMatchEnabled)
        // 关闭后原先被过滤的条目出现，并按相关性排序（完全匹配 105 在前，无关条目 20+10=30 在后）
        assertEquals(listOf("凡人修仙传", "其他影片"), off.visibleMovies.map { it.title })
        assertFalse(store.read().exactMatchEnabled)

        controller.setExactMatchEnabled(true)

        assertTrue(controller.state.value.exactMatchEnabled)
        assertEquals(listOf("凡人修仙传"), controller.state.value.visibleMovies.map { it.title })
        assertTrue(store.read().exactMatchEnabled)
    }

    @Test
    fun persistedExactMatchChoiceSurvivesRestart() = runTest {
        val prefs = FakeSharedPreferences()
        val api = SearchControllerTestSupport.SwitchableSourceApi(listOf(sourceA))
        api.respondRaw(
            sourceA,
            page(
                movieJson("其他影片", "2026"),
                movieJson("凡人修仙传", "2020"),
            ),
        )
        val firstStore = SharedPrefsUserDataStore(
            prefs,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        val first = controller(api, store = firstStore)
        first.start()
        first.search("凡人修仙传")
        first.setExactMatchEnabled(false)
        assertFalse(firstStore.read().exactMatchEnabled)

        // 模拟重启：新控制器 + 同一份 SharedPreferences 重新打开存储
        val restartedStore = SharedPrefsUserDataStore(
            prefs,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        val restarted = controller(api, store = restartedStore)
        // 读取完成前先按默认开启展示
        assertTrue(restarted.state.value.exactMatchEnabled)

        restarted.start()

        assertFalse(restarted.state.value.exactMatchEnabled)
        restarted.search("凡人修仙传")
        assertEquals(
            listOf("凡人修仙传", "其他影片"),
            restarted.state.value.visibleMovies.map { it.title },
        )
    }

    @Test
    fun startupLoadDoesNotOverrideAChoiceMadeBeforeItCompletes() = runTest {
        val store = InMemoryUserDataStore(UserData(exactMatchEnabled = false))
        val api = SearchControllerTestSupport.SwitchableSourceApi(listOf(sourceA))
        val controller = SearchController(
            repository = SearchRepository(api),
            sourcesProvider = { listOf(sourceA) },
            scope = CoroutineScope(StandardTestDispatcher(testScheduler)),
            userDataStore = store,
            currentYearProvider = { 2026 },
        )

        controller.start()
        controller.setExactMatchEnabled(true)
        assertTrue(controller.state.value.exactMatchEnabled)

        advanceUntilIdle()

        // 迟到的启动读取（旧值 false）不能覆盖用户刚做的选择；持久化写入新值 true
        assertTrue(controller.state.value.exactMatchEnabled)
        assertTrue(store.read().exactMatchEnabled)
    }

    @Test
    fun failedPreferenceReadOrWriteFallsBackGracefullyWithoutUndoingToggle() = runTest {
        val failingStore = object : UserDataStore {
            override suspend fun read(): UserData = throw IllegalStateException("corrupt")

            override suspend fun update(transform: (UserData) -> UserData): UserData =
                throw IllegalStateException("disk full")
        }
        val api = SearchControllerTestSupport.SwitchableSourceApi(listOf(sourceA))
        val controller = controller(api, store = failingStore)

        controller.start()
        assertTrue(controller.state.value.exactMatchEnabled)

        controller.setExactMatchEnabled(false)
        assertFalse(controller.state.value.exactMatchEnabled)

        controller.setExactMatchEnabled(true)
        assertTrue(controller.state.value.exactMatchEnabled)
    }

    @Test
    fun repeatSearchKeepsExactMatchChoiceAndScoresAgainstLatestKeyword() = runTest {
        val api = SearchControllerTestSupport.SwitchableSourceApi(listOf(sourceA))
        api.respond(sourceA, "凡人修仙传", "其他影片")
        val controller = controller(api)
        controller.search("凡人修仙传")
        controller.setExactMatchEnabled(false)
        assertEquals(
            listOf("凡人修仙传", "其他影片"),
            controller.state.value.visibleMovies.map { it.title },
        )

        // 新搜索沿用已关闭的精确匹配，关键词换成最新查询
        api.respond(sourceA, "xyz", "abcd", "abc", "xabc")
        controller.search("abc")

        val state = controller.state.value
        assertFalse(state.exactMatchEnabled)
        assertEquals("abc", state.keyword)
        // 年份缺失：完全匹配 100 → 前缀 80 → 包含 60 → 模糊 20
        assertEquals(
            listOf("abc", "abcd", "xabc", "xyz"),
            state.visibleMovies.map { it.title },
        )

        // 重新开启后按最新关键词 "abc" 过滤掉模糊匹配的 "xyz"
        controller.setExactMatchEnabled(true)
        assertEquals(
            listOf("abc", "abcd", "xabc"),
            controller.state.value.visibleMovies.map { it.title },
        )
    }

    @Test
    fun visibleMoviesCombineSourceFilterAndExactMatch() = runTest {
        val api = SearchControllerTestSupport.SwitchableSourceApi(listOf(sourceA, sourceB))
        api.respondRaw(sourceA, page(movieJson("凡人修仙传", "2020")))
        api.respondRaw(
            sourceB,
            page(
                movieJson("新凡人修仙传", "2024"),
                movieJson("其他影片", "2026"),
            ),
        )
        val controller = controller(api, sources = listOf(sourceA, sourceB))
        controller.search("凡人修仙传")
        assertEquals(
            listOf("凡人修仙传", "新凡人修仙传"),
            controller.state.value.visibleMovies.map { it.title },
        )

        controller.setSourceFilter(sourceB)
        assertEquals(
            listOf("新凡人修仙传"),
            controller.state.value.visibleMovies.map { it.title },
        )

        controller.setExactMatchEnabled(false)
        assertEquals(
            listOf("新凡人修仙传", "其他影片"),
            controller.state.value.visibleMovies.map { it.title },
        )
    }
}
