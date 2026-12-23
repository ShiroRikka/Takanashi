package com.github.shirorikka.takanashi.data.user

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

/**
 * 本地持久化的用户数据快照（存于 `takanashi_user`）。
 * 每个字段都带默认值，旧 JSON 缺字段可读，新增字段不破坏兼容。
 */
@Serializable
data class UserData(
    val themeMode: ThemeMode = ThemeMode.System,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val playerSpeed: Float = DEFAULT_PLAYER_SPEED,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val exactMatchEnabled: Boolean = DEFAULT_EXACT_MATCH_ENABLED,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val enabledBySourceApi: Map<String, Boolean> = emptyMap(),
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val sourceOrder: List<String> = emptyList(),
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val autoNextEpisode: Boolean = DEFAULT_AUTO_NEXT_EPISODE,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val adFilterEnabled: Boolean = DEFAULT_AD_FILTER_ENABLED,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @Serializable(with = FavoritesSerializer::class)
    val favorites: List<Favorite> = emptyList(),
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val searchHistory: List<SearchHistoryEntry> = emptyList(),
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val playRecords: List<PlayRecord> = emptyList(),
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val seedPresetId: String = SeedPreset.DEFAULT.id,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val dynamicColor: Boolean = DEFAULT_DYNAMIC_COLOR,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val oledOptimized: Boolean = DEFAULT_OLED_OPTIMIZED,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val useSystemFont: Boolean = DEFAULT_USE_SYSTEM_FONT,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val onboardingCompleted: Boolean = false,
    /** 持久化数据版本标记；低于 [CURRENT_USER_DATA_VERSION] 的旧数据读取时一次性清空旧播放记录。 */
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val userDataVersion: Int = CURRENT_USER_DATA_VERSION,
) {
    val normalizedPlayerSpeed: Float
        get() = normalizePlayerSpeed(playerSpeed)

    val seedPreset: SeedPreset
        get() = SeedPreset.fromId(seedPresetId)

    fun sanitized(): UserData {
        val needsPlayRecordsReset = userDataVersion < CURRENT_USER_DATA_VERSION
        val cleanVersion = if (needsPlayRecordsReset) CURRENT_USER_DATA_VERSION else userDataVersion
        val cleanSpeed = normalizedPlayerSpeed
        val cleanFavorites = sanitizeFavorites(favorites)
        val cleanEnabled = enabledBySourceApi.filterKeys { it.isNotBlank() }
        val cleanOrder = sourceOrder.filter { it.isNotBlank() }.distinct()
        val cleanHistory = sanitizeSearchHistory(searchHistory)
        val cleanRecords = if (needsPlayRecordsReset) emptyList() else sanitizePlayRecords(playRecords)
        val cleanPreset = seedPreset.id
        return if (
            userDataVersion == cleanVersion &&
            playerSpeed == cleanSpeed &&
            cleanFavorites === favorites &&
            cleanEnabled == enabledBySourceApi &&
            cleanOrder == sourceOrder &&
            cleanHistory == searchHistory &&
            cleanRecords == playRecords &&
            seedPresetId == cleanPreset
        ) {
            this
        } else {
            copy(
                playerSpeed = cleanSpeed,
                enabledBySourceApi = cleanEnabled,
                sourceOrder = cleanOrder,
                favorites = cleanFavorites,
                searchHistory = cleanHistory,
                playRecords = cleanRecords,
                seedPresetId = cleanPreset,
                userDataVersion = cleanVersion,
            )
        }
    }

    companion object {
        const val DEFAULT_PLAYER_SPEED = 1.0f
        const val DEFAULT_EXACT_MATCH_ENABLED = true
        const val DEFAULT_AUTO_NEXT_EPISODE = true
        const val DEFAULT_AD_FILTER_ENABLED = true
        const val DEFAULT_DYNAMIC_COLOR = false
        const val DEFAULT_OLED_OPTIMIZED = false
        const val DEFAULT_USE_SYSTEM_FONT = false

        val PLAYER_SPEED_OPTIONS: List<Float> =
            listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)

        fun normalizePlayerSpeed(speed: Float): Float =
            if (speed in PLAYER_SPEED_OPTIONS) speed else DEFAULT_PLAYER_SPEED
    }
}

/** 旧版本用户数据没有版本标记，按 0 处理。 */
const val LEGACY_USER_DATA_VERSION: Int = 0

/** 当前用户数据版本；首次读取旧版本数据时一次性清空旧播放记录并写入该标记。 */
const val CURRENT_USER_DATA_VERSION: Int = 1

private fun sanitizeFavorites(favorites: List<Favorite>): List<Favorite> {
    val deduped = LinkedHashMap<FavoriteKey, Favorite>(favorites.size)
    favorites.forEach { favorite ->
        if (favorite.ruleId.isNotBlank() && favorite.vodId.isNotBlank()) {
            deduped[favorite.key] = favorite
        }
    }
    val cleaned = deduped.values.sortedByDescending { it.savedAtMillis }
    return if (cleaned == favorites) favorites else cleaned
}
