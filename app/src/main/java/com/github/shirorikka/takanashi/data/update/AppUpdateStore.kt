package com.github.shirorikka.takanashi.data.update

import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 应用更新偏好的持久化边界。
 *
 * 生产实现为 SharedPreferences `takanashi_update`；测试用 [InMemoryAppUpdateStore]。
 * 数据缺失或损坏时宽容回退默认值（自动检查默认开启，未跳过任何版本）。
 */
interface AppUpdateStore {

    /** 是否开启冷启动自动检查，默认 `true`。 */
    suspend fun loadAutoCheckEnabled(): Boolean

    suspend fun saveAutoCheckEnabled(enabled: Boolean)

    /** 已跳过的版本号（归一化后的 `x.y.z`）；未跳过返回 `null`。 */
    suspend fun loadSkippedVersion(): String?

    /** 保存跳过版本；`null` 或空白表示清除记录。 */
    suspend fun saveSkippedVersion(version: String?)
}

/**
 * SharedPreferences 实现：`auto_check_enabled`（布尔，默认 `true`）与
 * `skipped_version`（字符串，空为未跳过）。读写切到 [ioDispatcher]，损坏类型宽容回退默认。
 */
class SharedPrefsAppUpdateStore(
    private val prefs: SharedPreferences,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AppUpdateStore {

    private val mutex = Mutex()

    override suspend fun loadAutoCheckEnabled(): Boolean = withContext(ioDispatcher) {
        try {
            prefs.getBoolean(KEY_AUTO_CHECK_ENABLED, DEFAULT_AUTO_CHECK_ENABLED)
        } catch (_: ClassCastException) {
            DEFAULT_AUTO_CHECK_ENABLED
        }
    }

    override suspend fun saveAutoCheckEnabled(enabled: Boolean) = mutex.withLock {
        withContext(ioDispatcher) {
            prefs.edit().putBoolean(KEY_AUTO_CHECK_ENABLED, enabled).commit()
            Unit
        }
    }

    override suspend fun loadSkippedVersion(): String? = withContext(ioDispatcher) {
        val raw = try {
            prefs.getString(KEY_SKIPPED_VERSION, null)
        } catch (_: ClassCastException) {
            null
        }
        normalizeSkippedVersion(raw)
    }

    override suspend fun saveSkippedVersion(version: String?) = mutex.withLock {
        withContext(ioDispatcher) {
            val normalized = normalizeSkippedVersion(version)
            val editor = prefs.edit()
            if (normalized == null) editor.remove(KEY_SKIPPED_VERSION) else editor.putString(KEY_SKIPPED_VERSION, normalized)
            editor.commit()
            Unit
        }
    }

    private fun normalizeSkippedVersion(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return ReleaseVersionPolicy.normalizeVersion(trimmed).takeIf(String::isNotEmpty)
    }

    companion object {
        const val KEY_AUTO_CHECK_ENABLED = "auto_check_enabled"
        const val KEY_SKIPPED_VERSION = "skipped_version"
        const val DEFAULT_AUTO_CHECK_ENABLED = true
    }
}

/** 测试与预览用的内存实现。 */
class InMemoryAppUpdateStore(
    initialAutoCheckEnabled: Boolean = true,
    initialSkippedVersion: String? = null,
) : AppUpdateStore {

    private var autoCheckEnabled: Boolean = initialAutoCheckEnabled
    private var skippedVersion: String? = normalizeSkippedVersion(initialSkippedVersion)

    override suspend fun loadAutoCheckEnabled(): Boolean = autoCheckEnabled

    override suspend fun saveAutoCheckEnabled(enabled: Boolean) {
        autoCheckEnabled = enabled
    }

    override suspend fun loadSkippedVersion(): String? = skippedVersion

    override suspend fun saveSkippedVersion(version: String?) {
        skippedVersion = normalizeSkippedVersion(version)
    }

    private fun normalizeSkippedVersion(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return ReleaseVersionPolicy.normalizeVersion(trimmed).takeIf(String::isNotEmpty)
    }
}
