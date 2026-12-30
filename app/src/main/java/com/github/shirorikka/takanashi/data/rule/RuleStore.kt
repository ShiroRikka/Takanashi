package com.github.shirorikka.takanashi.data.rule

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * 已安装规则与自定义规则仓库地址的持久化边界。
 * 生产实现为 SharedPreferences `takanashi_rules`；测试用 [InMemoryRuleStore]。
 */
interface RuleStore {
    suspend fun loadRules(): List<InstalledRule>
    suspend fun saveRules(rules: List<InstalledRule>)
    suspend fun loadCustomRepositoryUrl(): String?
    suspend fun saveCustomRepositoryUrl(url: String?)
}

/**
 * SharedPreferences 实现：已安装规则以 JSON 数组存入 `installed_rules_json`，
 * 自定义仓库地址存入 `custom_repository_url`。损坏数据宽容回退为空。
 */
class SharedPrefsRuleStore(
    private val prefs: SharedPreferences,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : RuleStore {

    private val mutex = Mutex()

    override suspend fun loadRules(): List<InstalledRule> = withContext(ioDispatcher) {
        decodeRules(prefs.getString(KEY_RULES, null))
    }

    override suspend fun saveRules(rules: List<InstalledRule>) = mutex.withLock {
        withContext(ioDispatcher) {
            val encoded = RULE_JSON.encodeToString(ListSerializer(InstalledRule.serializer()), rules)
            prefs.edit(commit = true) { putString(KEY_RULES, encoded) }
            Unit
        }
    }

    override suspend fun loadCustomRepositoryUrl(): String? = withContext(ioDispatcher) {
        prefs.getString(KEY_CUSTOM_REPOSITORY_URL, null)?.trim()?.takeIf(String::isNotEmpty)
    }

    override suspend fun saveCustomRepositoryUrl(url: String?) = mutex.withLock {
        withContext(ioDispatcher) {
            prefs.edit(commit = true) {
                if (url.isNullOrBlank()) remove(KEY_CUSTOM_REPOSITORY_URL) else putString(KEY_CUSTOM_REPOSITORY_URL, url)
            }
            Unit
        }
    }

    companion object {
        /** SharedPreferences 文件名；改名会丢失已安装规则与自定义仓库地址。 */
        internal const val PREFS_NAME = "takanashi_rules"
        const val KEY_RULES = "installed_rules_json"
        const val KEY_CUSTOM_REPOSITORY_URL = "custom_repository_url"

        /**
         * 同步读取有效已安装规则数量（供进程级更新控制器的冷启动判断使用）：
         * 与 [loadRules] 共用同一份宽容解码与有效性过滤，缺失或损坏数据均返回 0。
         */
        internal fun installedCount(prefs: SharedPreferences): Int =
            decodeRules(prefs.getString(KEY_RULES, null)).size
    }
}

private val RULE_JSON = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    encodeDefaults = true
}

private fun decodeRules(raw: String?): List<InstalledRule> {
    if (raw.isNullOrBlank()) return emptyList()
    return try {
        RULE_JSON.decodeFromString(ListSerializer(InstalledRule.serializer()), raw)
            .filter { it.id.isNotBlank() && it.name.isNotBlank() && it.api.isNotBlank() }
    } catch (_: Exception) {
        emptyList()
    }
}

/** 测试与预览用的内存实现。 */
class InMemoryRuleStore(
    initialRules: List<InstalledRule> = emptyList(),
    initialCustomRepositoryUrl: String? = null,
) : RuleStore {
    private var rules: List<InstalledRule> = initialRules
    private var customUrl: String? = initialCustomRepositoryUrl

    override suspend fun loadRules(): List<InstalledRule> = rules

    override suspend fun saveRules(rules: List<InstalledRule>) {
        this.rules = rules
    }

    override suspend fun loadCustomRepositoryUrl(): String? = customUrl

    override suspend fun saveCustomRepositoryUrl(url: String?) {
        customUrl = url?.trim()?.takeIf(String::isNotEmpty)
    }
}
