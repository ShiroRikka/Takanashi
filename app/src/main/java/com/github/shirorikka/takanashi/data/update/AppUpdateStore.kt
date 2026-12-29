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
 * 数据缺失或损坏时宽容回退默认值（自动检查默认开启，未跳过任何版本，下载状态空闲）。
 */
interface AppUpdateStore {

    /** 是否开启冷启动自动检查，默认 `true`。 */
    suspend fun loadAutoCheckEnabled(): Boolean

    suspend fun saveAutoCheckEnabled(enabled: Boolean)

    /** 已跳过的版本号（归一化后的 `x.y.z`）；未跳过返回 `null`。 */
    suspend fun loadSkippedVersion(): String?

    /** 保存跳过版本；`null` 或空白表示清除记录。 */
    suspend fun saveSkippedVersion(version: String?)

    /** 上次会话保留的下载状态；无记录或损坏时返回 [AppUpdateDownloadState.Idle]。 */
    suspend fun loadDownloadState(): AppUpdateDownloadState

    /** 保存下载状态（跨会话保留）；[AppUpdateDownloadState.Idle] 清除记录。 */
    suspend fun saveDownloadState(state: AppUpdateDownloadState)
}

/**
 * SharedPreferences 实现：`auto_check_enabled`（布尔，默认 `true`）、
 * `skipped_version`（字符串，空为未跳过）与下载状态（`download_state` 状态标记 +
 * `download_version` / `download_file_name` / `download_file_path` / `download_sha256` /
 * `download_bytes` / `download_total` / `download_message` 字段）。
 * 读写切到 [ioDispatcher]，损坏类型宽容回退默认。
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

    override suspend fun loadDownloadState(): AppUpdateDownloadState = withContext(ioDispatcher) {
        val state = stringOrNull(KEY_DOWNLOAD_STATE) ?: return@withContext AppUpdateDownloadState.Idle
        val version = stringOrNull(KEY_DOWNLOAD_VERSION)?.trim().orEmpty()
        if (version.isEmpty()) return@withContext AppUpdateDownloadState.Idle
        when (state) {
            STATE_DOWNLOADING -> AppUpdateDownloadState.Downloading(
                versionName = version,
                fileName = stringOrNull(KEY_DOWNLOAD_FILE_NAME)?.trim().orEmpty(),
                bytesDownloaded = longOrZero(KEY_DOWNLOAD_BYTES),
                totalBytes = longOrZero(KEY_DOWNLOAD_TOTAL),
            )
            STATE_COMPLETED -> {
                val filePath = stringOrNull(KEY_DOWNLOAD_FILE_PATH)?.trim().orEmpty()
                val sha256 = UpdateDigest.parseHex(stringOrNull(KEY_DOWNLOAD_SHA256))
                if (filePath.isEmpty() || sha256 == null) {
                    AppUpdateDownloadState.Idle
                } else {
                    AppUpdateDownloadState.Completed(
                        versionName = version,
                        filePath = filePath,
                        sha256 = sha256,
                        sizeBytes = longOrZero(KEY_DOWNLOAD_BYTES),
                    )
                }
            }
            STATE_FAILED -> AppUpdateDownloadState.Failed(
                versionName = version,
                message = stringOrNull(KEY_DOWNLOAD_MESSAGE)?.trim().orEmpty().ifEmpty { "下载失败" },
            )
            STATE_CANCELLED -> AppUpdateDownloadState.Cancelled(version)
            else -> AppUpdateDownloadState.Idle
        }
    }

    override suspend fun saveDownloadState(state: AppUpdateDownloadState) = mutex.withLock {
        withContext(ioDispatcher) {
            val editor = prefs.edit()
            if (state is AppUpdateDownloadState.Idle) {
                DOWNLOAD_STATE_KEYS.forEach(editor::remove)
                editor.commit()
                return@withContext
            }
            editor.putString(KEY_DOWNLOAD_VERSION, state.versionName.orEmpty())
            when (state) {
                is AppUpdateDownloadState.Downloading -> {
                    editor.putString(KEY_DOWNLOAD_STATE, STATE_DOWNLOADING)
                    editor.putString(KEY_DOWNLOAD_FILE_NAME, state.fileName)
                    editor.putLong(KEY_DOWNLOAD_BYTES, state.bytesDownloaded)
                    editor.putLong(KEY_DOWNLOAD_TOTAL, state.totalBytes)
                }
                is AppUpdateDownloadState.Completed -> {
                    editor.putString(KEY_DOWNLOAD_STATE, STATE_COMPLETED)
                    editor.putString(KEY_DOWNLOAD_FILE_PATH, state.filePath)
                    editor.putString(KEY_DOWNLOAD_SHA256, state.sha256)
                    editor.putLong(KEY_DOWNLOAD_BYTES, state.sizeBytes)
                }
                is AppUpdateDownloadState.Failed -> {
                    editor.putString(KEY_DOWNLOAD_STATE, STATE_FAILED)
                    editor.putString(KEY_DOWNLOAD_MESSAGE, state.message)
                }
                is AppUpdateDownloadState.Cancelled -> {
                    editor.putString(KEY_DOWNLOAD_STATE, STATE_CANCELLED)
                }
                AppUpdateDownloadState.Idle -> Unit
            }
            editor.commit()
            Unit
        }
    }

    private fun stringOrNull(key: String): String? = try {
        prefs.getString(key, null)
    } catch (_: ClassCastException) {
        null
    }

    private fun longOrZero(key: String): Long = try {
        prefs.getLong(key, 0L).coerceAtLeast(0L)
    } catch (_: ClassCastException) {
        0L
    }

    companion object {
        /** SharedPreferences 文件名；改名会丢失已保存的应用更新偏好。 */
        internal const val PREFS_NAME = "takanashi_update"

        const val KEY_AUTO_CHECK_ENABLED = "auto_check_enabled"
        const val KEY_SKIPPED_VERSION = "skipped_version"
        const val DEFAULT_AUTO_CHECK_ENABLED = true

        const val KEY_DOWNLOAD_STATE = "download_state"
        const val KEY_DOWNLOAD_VERSION = "download_version"
        const val KEY_DOWNLOAD_FILE_NAME = "download_file_name"
        const val KEY_DOWNLOAD_FILE_PATH = "download_file_path"
        const val KEY_DOWNLOAD_SHA256 = "download_sha256"
        const val KEY_DOWNLOAD_BYTES = "download_bytes"
        const val KEY_DOWNLOAD_TOTAL = "download_total"
        const val KEY_DOWNLOAD_MESSAGE = "download_message"

        const val STATE_DOWNLOADING = "downloading"
        const val STATE_COMPLETED = "completed"
        const val STATE_FAILED = "failed"
        const val STATE_CANCELLED = "cancelled"

        private val DOWNLOAD_STATE_KEYS = listOf(
            KEY_DOWNLOAD_STATE,
            KEY_DOWNLOAD_VERSION,
            KEY_DOWNLOAD_FILE_NAME,
            KEY_DOWNLOAD_FILE_PATH,
            KEY_DOWNLOAD_SHA256,
            KEY_DOWNLOAD_BYTES,
            KEY_DOWNLOAD_TOTAL,
            KEY_DOWNLOAD_MESSAGE,
        )
    }
}

/** 归一化跳过版本：去空白与 `v` 前缀，空串视为未跳过（null）。 */
private fun normalizeSkippedVersion(raw: String?): String? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    return ReleaseVersionPolicy.normalizeVersion(trimmed).takeIf(String::isNotEmpty)
}

/** 测试与预览用的内存实现。 */
class InMemoryAppUpdateStore(
    initialAutoCheckEnabled: Boolean = true,
    initialSkippedVersion: String? = null,
    initialDownloadState: AppUpdateDownloadState = AppUpdateDownloadState.Idle,
) : AppUpdateStore {

    private var autoCheckEnabled: Boolean = initialAutoCheckEnabled
    private var skippedVersion: String? = normalizeSkippedVersion(initialSkippedVersion)
    private var downloadState: AppUpdateDownloadState = initialDownloadState

    override suspend fun loadAutoCheckEnabled(): Boolean = autoCheckEnabled

    override suspend fun saveAutoCheckEnabled(enabled: Boolean) {
        autoCheckEnabled = enabled
    }

    override suspend fun loadSkippedVersion(): String? = skippedVersion

    override suspend fun saveSkippedVersion(version: String?) {
        skippedVersion = normalizeSkippedVersion(version)
    }

    override suspend fun loadDownloadState(): AppUpdateDownloadState = downloadState

    override suspend fun saveDownloadState(state: AppUpdateDownloadState) {
        downloadState = state
    }
}
