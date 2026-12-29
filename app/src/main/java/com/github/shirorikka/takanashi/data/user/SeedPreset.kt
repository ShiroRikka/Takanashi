package com.github.shirorikka.takanashi.data.user

import androidx.annotation.StringRes
import com.github.shirorikka.takanashi.R

/** 9 套主题种子色预设（默认清爽绿）。 */
enum class SeedPreset(
    val id: String,
    @get:StringRes val nameRes: Int,
    val seedArgb: Long,
) {
    FreshGreen("fresh-green", R.string.seed_fresh_green, 0xFF22C55E),
    Teal("teal", R.string.seed_teal, 0xFF009688),
    Blue("blue", R.string.seed_blue, 0xFF2196F3),
    Indigo("indigo", R.string.seed_indigo, 0xFF3F51B5),
    Violet("violet", R.string.seed_violet, 0xFF6750A4),
    Pink("pink", R.string.seed_pink, 0xFFE91E63),
    Yellow("yellow", R.string.seed_yellow, 0xFFFFEB3B),
    Orange("orange", R.string.seed_orange, 0xFFFF9800),
    DeepOrange("deep-orange", R.string.seed_deep_orange, 0xFFFF5722),
    ;

    companion object {
        val DEFAULT: SeedPreset = FreshGreen

        fun fromId(id: String?): SeedPreset =
            entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}
