package com.github.shirorikka.takanashi.data.user

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * [UserDataStore] 的生产实现：SharedPreferences 里保存一份 JSON 文档。
 *
 * - 读写都切到 [ioDispatcher]（默认 IO 线程），不阻塞主线程；
 * - 读-改-写由 [Mutex] 串行化，不同功能并发更新不会互相覆盖；
 * - 数据缺失、JSON 损坏或字段非法（如未知主题枚举值）时宽容回退默认值，不抛异常；
 *   损坏后下一次 [update] 会写回合法 JSON 覆盖坏数据；
 * - 旧版本 JSON 缺少版本标记时一次性清空 `playRecords` 并写回带当前版本标记的快照。
 */
class SharedPrefsUserDataStore(
    private val prefs: SharedPreferences,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : UserDataStore {

    private val mutex = Mutex()

    override suspend fun read(): UserData = mutex.withLock {
        withContext(ioDispatcher) {
            val decoded = decodeUserData(prefs.getString(KEY_USER_DATA, null))
            if (decoded.migrated) {
                persist(decoded.data)
            }
            decoded.data
        }
    }

    override suspend fun update(transform: (UserData) -> UserData): UserData = mutex.withLock {
        withContext(ioDispatcher) {
            val current = decodeUserData(prefs.getString(KEY_USER_DATA, null)).data
            val updated = transform(current).sanitized()
            persist(updated)
            updated
        }
    }

    private fun persist(data: UserData) {
        val encoded = USER_DATA_JSON.encodeToString(UserData.serializer(), data)
        prefs.edit(commit = true) { putString(KEY_USER_DATA, encoded) }
    }

    companion object {
        /** SharedPreferences 文件名；改名会丢失已保存的用户偏好。 */
        internal const val PREFS_NAME = "takanashi_user"

        /** SharedPreferences 中保存用户数据 JSON 的键；改名会丢失已保存的用户偏好。 */
        const val KEY_USER_DATA = "user_data_json"

        /** 用户数据快照中的版本标记字段名；旧 JSON 缺该键视为旧版本。 */
        const val KEY_USER_DATA_VERSION = "userDataVersion"

        /**
         * 同步读取引导完成标记（供进程级更新控制器的冷启动判断使用，不触发迁移写盘）：
         * 与 [read] 共用同一份宽容解码与默认值回退，缺失或损坏数据均返回 false。
         */
        internal fun onboardingCompleted(prefs: SharedPreferences): Boolean {
            val raw = prefs.getString(KEY_USER_DATA, null)
            if (raw.isNullOrBlank()) return false
            return decodeUserData(raw).data.onboardingCompleted
        }
    }
}

private val USER_DATA_JSON = Json {
    // 未来版本新增的字段：旧版本读取时忽略，不当作损坏
    ignoreUnknownKeys = true
    // 未知枚举值或 null 回退到字段默认值（UserData 每个字段都必须有默认值）
    coerceInputValues = true
    encodeDefaults = true
}

private data class DecodedUserData(
    val data: UserData,
    val migrated: Boolean,
)

private fun decodeUserData(raw: String?): DecodedUserData {
    if (raw.isNullOrBlank()) return DecodedUserData(UserData(), migrated = false)
    return try {
        val hasVersionMarker = (USER_DATA_JSON.parseToJsonElement(raw) as? JsonObject)
            ?.containsKey(SharedPrefsUserDataStore.KEY_USER_DATA_VERSION) == true
        val parsed = USER_DATA_JSON.decodeFromString(UserData.serializer(), raw)
        val candidate = if (hasVersionMarker) {
            parsed
        } else {
            parsed.copy(userDataVersion = LEGACY_USER_DATA_VERSION)
        }
        val clean = candidate.sanitized()
        DecodedUserData(
            data = clean,
            // 无版本标记的旧 JSON 按 LEGACY 处理；低于当前版本即需写回迁移后的快照
            migrated = candidate.userDataVersion < CURRENT_USER_DATA_VERSION,
        )
    } catch (cause: Exception) {
        // 损坏的数据宽容回退默认；下一次 update 会用合法 JSON 覆盖
        DecodedUserData(UserData(), migrated = false)
    }
}
