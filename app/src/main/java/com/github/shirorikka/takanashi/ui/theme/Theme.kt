package com.github.shirorikka.takanashi.ui.theme

import android.provider.Settings
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import com.github.shirorikka.takanashi.data.user.SeedPreset
import com.github.shirorikka.takanashi.data.user.ThemeMode

/** 系统「减少动画」状态（开启时动效降级为即时切换）。 */
val LocalReduceMotion = staticCompositionLocalOf { false }

/**
 * 全应用主题入口：驱动整棵 Compose 树的配色、字体与形状。
 */
@Composable
fun TakanashiTheme(
    themeMode: ThemeMode = ThemeMode.System,
    seedPreset: SeedPreset = SeedPreset.DEFAULT,
    dynamicColor: Boolean = false,
    oledOptimized: Boolean = false,
    useSystemFont: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val darkTheme = themeMode.useDarkColors(isSystemInDarkTheme())
    val dynamicLight = if (dynamicColor) {
        dynamicLightColorScheme(context)
    } else {
        null
    }
    val dynamicDark = if (dynamicColor) {
        dynamicDarkColorScheme(context)
    } else {
        null
    }
    val colorScheme = TakanashiColorSchemes.resolve(
        darkTheme = darkTheme,
        preset = seedPreset,
        dynamicColor = dynamicColor,
        oledOptimized = oledOptimized,
        dynamicLight = dynamicLight,
        dynamicDark = dynamicDark,
    )
    val reduceMotion = runCatching {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }.getOrDefault(false)
    CompositionLocalProvider(LocalReduceMotion provides reduceMotion) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = TakanashiTypography(useSystemFont),
            shapes = TakanashiShapes,
            content = content,
        )
    }
}
