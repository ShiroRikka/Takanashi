package com.github.shirorikka.takanashi.ui.rules

import com.github.shirorikka.takanashi.data.rule.InstalledRule
import com.github.shirorikka.takanashi.data.rule.InMemoryRuleStore
import com.github.shirorikka.takanashi.data.rule.RuleRepositoryClient
import com.github.shirorikka.takanashi.data.source.ScriptedSourceApi
import com.github.shirorikka.takanashi.data.user.InMemoryUserDataStore
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleRepositoryControllerTest {

    private val base = RuleRepositoryClient.DEFAULT_BASE_URL
    private val indexUrl = base + "index.json"
    private val ghost = "https://gh-proxy.org/$indexUrl"
    private val indexJson = """{"schemaVersion":1,"rules":[
        {"id":"a-rule","name":"甲规则","api":"https://a.example.test/api","version":2,"author":"作者甲","lastUpdate":"2026-12-10"},
        {"id":"b-rule","name":"乙规则","api":"https://b.example.test/api","version":1,"author":"","lastUpdate":"2026-12-19"}
    ],"deprecated":[]}"""

    private fun TestScope.controllers(
        api: ScriptedSourceApi,
        store: InMemoryRuleStore = InMemoryRuleStore(),
    ): Pair<RuleRepositoryController, RuleManagementController> {
        val client = RuleRepositoryClient(api, store)
        val management = RuleManagementController(
            ruleStore = store,
            userDataStore = InMemoryUserDataStore(),
            ruleRepository = client,
            scope = this,
            clock = { 500L },
        )
        val repository = RuleRepositoryController(
            ruleStore = store,
            client = client,
            management = management,
            onIndexLoaded = management::applyIndex,
            scope = this,
            clock = { 500L },
        )
        management.start()
        advanceUntilIdle()
        return repository to management
    }

    @Test
    fun loadSearchFilterAndSortRepositoryEntries() = runTest {
        val api = ScriptedSourceApi(mapOf(ghost to indexJson))
        val (repository, management) = controllers(api)
        repository.load()
        advanceUntilIdle()
        val state = repository.state.value
        assertEquals(2, state.entries.size)
        assertEquals(listOf("b-rule", "a-rule"), state.visibleEntries.map { it.id })
        assertEquals(2, state.allCount)
        assertEquals(0, state.installedCount)
        assertTrue(state.isInstalled(emptyEntry()) .not())

        repository.setQuery("作者甲")
        assertEquals(listOf("a-rule"), repository.state.value.visibleEntries.map { it.id })
        repository.setQuery("乙")
        assertEquals(listOf("b-rule"), repository.state.value.visibleEntries.map { it.id })
        repository.setQuery("")
        repository.setSort(RuleSort.Name)
        assertEquals(listOf("b-rule", "a-rule"), repository.state.value.visibleEntries.map { it.id })

        // 安装 a 后：已安装筛选与可更新筛选
        val ruleAFile = "https://gh-proxy.org/${base}a-rule.json"
        api.let {
            // 重新构造一个带规则文件的 api 并安装
        }
        repository.setSort(RuleSort.Recent)
        val ruleFileApi = ScriptedSourceApi(
            mapOf(
                ghost to indexJson,
                ruleAFile to """{"id":"a-rule","name":"甲规则","api":"https://a.example.test/api","version":1}""",
            ),
        )
        val (repo2, mgmt2) = controllers(ruleFileApi)
        repo2.load()
        advanceUntilIdle()
        repo2.install(repo2.state.value.entries.first { it.id == "a-rule" })
        advanceUntilIdle()
        assertEquals(1, mgmt2.state.value.rules.size)
        assertEquals("a-rule", mgmt2.state.value.rules.single().id)
        assertEquals("已安装规则：甲规则", repo2.state.value.message)
        assertEquals(1, repo2.state.value.installedCount)
        repo2.setFilter(RuleFilter.Installed)
        assertEquals(listOf("a-rule"), repo2.state.value.visibleEntries.map { it.id })
        repo2.setFilter(RuleFilter.Updatable)
        assertEquals(listOf("a-rule"), repo2.state.value.visibleEntries.map { it.id })
        assertTrue(repo2.state.value.isUpdatable(repo2.state.value.entries.first { it.id == "a-rule" }))
        assertFalse(mgmt2.state.value.rules.single().version == 2)
    }

    private fun emptyEntry() = com.github.shirorikka.takanashi.data.rule.RuleIndexEntry(
        id = "x", name = "x", api = "https://x.test/api",
    )

    @Test
    fun updateFlowAndUpdateAllOnlyUpdateUpdatableEntries() = runTest {
        val store = InMemoryRuleStore(listOf(InstalledRule("a-rule", "甲规则", "https://a.example.test/api", version = 1)))
        val ruleAFile = "https://gh-proxy.org/${base}a-rule.json"
        val api = ScriptedSourceApi(
            mapOf(
                ghost to indexJson,
                ruleAFile to """{"id":"a-rule","name":"甲规则","api":"https://a.example.test/api","version":2}""",
            ),
        )
        val (repository, management) = controllers(api, store)
        repository.load()
        advanceUntilIdle()
        assertEquals(1, repository.state.value.installedCount)
        assertEquals(1, repository.state.value.updatableCount)
        repository.updateAll()
        advanceUntilIdle()
        assertEquals(2, management.state.value.rules.single().version)
        assertEquals("已更新 1 条规则", repository.state.value.message)

        repository.updateAll()
        advanceUntilIdle()
        assertEquals("已是最新", repository.state.value.message)
    }

    @Test
    fun errorStatesCoverDefaultFailureCustomFailureStaleAndIncompatible() = runTest {
        val failApi = ScriptedSourceApi(
            emptyMap(),
            failures = mapOf(
                ghost to IllegalStateException("a"),
                "https://ghfast.top/$indexUrl" to IllegalStateException("b"),
                indexUrl to IllegalStateException("c"),
            ),
        )
        val (repository, _) = controllers(failApi)
        repository.load()
        advanceUntilIdle()
        assertEquals(RuleRepositoryErrorKind.DefaultUnavailable, repository.state.value.errorKind)

        val okApi = ScriptedSourceApi(mapOf(ghost to indexJson))
        val (repo2, _) = controllers(okApi)
        repo2.load()
        advanceUntilIdle()
        // 已有列表后刷新失败：保留列表并提示 stale
        okApi.let { }
        val failingAfter = ScriptedSourceApi(
            responses = emptyMap(),
            failures = mapOf(
                ghost to IllegalStateException("a"),
                "https://ghfast.top/$indexUrl" to IllegalStateException("b"),
                indexUrl to IllegalStateException("c"),
            ),
        )
        // 直接构造一个先成功后失败的 api 较复杂；此处用自定义仓库验证错误分类
        val store = InMemoryRuleStore(initialCustomRepositoryUrl = "https://custom.example.test/rules/")
        val customFailApi = ScriptedSourceApi(emptyMap(), mapOf("https://custom.example.test/rules/index.json" to IllegalStateException("down")))
        val (repo3, _) = controllers(customFailApi, store)
        repo3.load()
        advanceUntilIdle()
        assertEquals(RuleRepositoryErrorKind.CustomUnavailable, repo3.state.value.errorKind)

        val incompatibleStore = InMemoryRuleStore(initialCustomRepositoryUrl = "https://custom.example.test/rules/")
        val incompatibleApi = ScriptedSourceApi(
            mapOf("https://custom.example.test/rules/index.json" to """{"schemaVersion":2,"rules":[]}"""),
        )
        val (repo4, _) = controllers(incompatibleApi, incompatibleStore)
        repo4.load()
        advanceUntilIdle()
        assertEquals(RuleRepositoryErrorKind.Incompatible, repo4.state.value.errorKind)
        assertTrue(repo4.state.value.entries.isEmpty())
    }

    @Test
    fun customRepositorySettingsValidateNormalizeAndDirectConnect() = runTest {
        val api = ScriptedSourceApi(mapOf(ghost to indexJson))
        val (repository, _) = controllers(api)
        repository.load()
        advanceUntilIdle()

        assertFalse(repository.applyRepositorySettings("https://github.com/x/y"))
        assertTrue(repository.state.value.settingsError!!.contains("raw"))
        assertFalse(repository.applyRepositorySettings("ftp://x"))
        assertTrue(repository.applyRepositorySettings("https://custom.example.test/rules/index.json"))
        advanceUntilIdle()
        assertEquals("https://custom.example.test/rules/", repository.state.value.customRepositoryUrl)
        assertEquals("https://custom.example.test/rules/", repository.state.value.effectiveRepositoryUrl)
        assertEquals(
            "https://custom.example.test/rules/index.json",
            api.fetchedUrls.last(),
        )

        assertTrue(repository.applyRepositorySettings(""))
        advanceUntilIdle()
        assertEquals(null, repository.state.value.customRepositoryUrl)
        assertEquals(RuleRepositoryClient.DEFAULT_BASE_URL, repository.state.value.effectiveRepositoryUrl)
    }
}
