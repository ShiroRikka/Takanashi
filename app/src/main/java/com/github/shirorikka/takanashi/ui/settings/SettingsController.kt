package com.github.shirorikka.takanashi.ui.settings

import com.github.shirorikka.takanashi.data.user.AdFilterPreference
import com.github.shirorikka.takanashi.data.user.SeedPreset
import com.github.shirorikka.takanashi.data.user.ThemeMode
import com.github.shirorikka.takanashi.data.user.UserData
import com.github.shirorikka.takanashi.data.user.UserDataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 缓存清理结果反馈。 */
enum class CacheClearResult {
    Cleared,
    Failed,
}

/** 外观设置状态（由 `takanashi_user` 持久化）。 */
data class AppearanceUiState(
    val themeMode: ThemeMode = ThemeMode.System,
    val seedPreset: SeedPreset = SeedPreset.DEFAULT,
    val dynamicColor: Boolean = UserData.DEFAULT_DYNAMIC_COLOR,
    val oledOptimized: Boolean = UserData.DEFAULT_OLED_OPTIMIZED,
    val useSystemFont: Boolean = UserData.DEFAULT_USE_SYSTEM_FONT,
)

/**
 * 外观设置、广告过滤开关、全局主题与缓存清理状态持有者。每个设置项立即生效并异步持久化到 [UserDataStore]；
 * 广告过滤开关委托注入的 [AdFilterPreference] 单一真源（与播放器、中转投屏共用同一实例）。
 * 生产由 MainActivity 注入从 Activity 父作用域派生的主线程作用域，Activity 销毁时随之取消；
 * 但一次性设置持久化写入脱离已取消的父 Job 运行至完成，避免退出瞬间的最后一次切换丢失。
 */
class SettingsController(
    private val userDataStore: UserDataStore,
    private val cacheCleaner: ImageCacheCleaner,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val adFilterPreference: AdFilterPreference,
) {

    /** 广告过滤开关：与播放器、中转投屏共用同一个 [AdFilterPreference] 真源。 */
    val adFilterEnabled: StateFlow<Boolean> = adFilterPreference.enabled

    fun setAdFilterEnabled(enabled: Boolean) {
        adFilterPreference.setEnabled(enabled)
    }

    private val _appearance = MutableStateFlow(AppearanceUiState())
    val appearance: StateFlow<AppearanceUiState> = _appearance.asStateFlow()

    private val _themeMode = MutableStateFlow(ThemeMode.System)

    /** 兼容读取：当前主题模式。 */
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    private val _cacheClearResult = MutableStateFlow<CacheClearResult?>(null)
    val cacheClearResult: StateFlow<CacheClearResult?> = _cacheClearResult.asStateFlow()

    private var started = false
    private val touched = mutableSetOf<String>()

    fun start() {
        if (started) return
        started = true
        scope.launch {
            val stored = try {
                userDataStore.read()
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: Exception) {
                UserData()
            }
            _appearance.value = AppearanceUiState(
                themeMode = if ("theme" in touched) _appearance.value.themeMode else stored.themeMode,
                seedPreset = if ("seed" in touched) _appearance.value.seedPreset else stored.seedPreset,
                dynamicColor = if ("dynamic" in touched) _appearance.value.dynamicColor else stored.dynamicColor,
                oledOptimized = if ("oled" in touched) _appearance.value.oledOptimized else stored.oledOptimized,
                useSystemFont = if ("font" in touched) _appearance.value.useSystemFont else stored.useSystemFont,
            )
            _themeMode.value = _appearance.value.themeMode
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        touched += "theme"
        _appearance.value = _appearance.value.copy(themeMode = mode)
        _themeMode.value = mode
        persist { it.copy(themeMode = mode) }
    }

    fun setSeedPreset(preset: SeedPreset) {
        touched += "seed"
        _appearance.value = _appearance.value.copy(seedPreset = preset)
        persist { it.copy(seedPresetId = preset.id) }
    }

    fun setDynamicColor(enabled: Boolean) {
        touched += "dynamic"
        _appearance.value = _appearance.value.copy(dynamicColor = enabled)
        persist { it.copy(dynamicColor = enabled) }
    }

    fun setOledOptimized(enabled: Boolean) {
        touched += "oled"
        _appearance.value = _appearance.value.copy(oledOptimized = enabled)
        persist { it.copy(oledOptimized = enabled) }
    }

    fun setUseSystemFont(enabled: Boolean) {
        touched += "font"
        _appearance.value = _appearance.value.copy(useSystemFont = enabled)
        persist { it.copy(useSystemFont = enabled) }
    }

    private fun persist(transform: (UserData) -> UserData) {
        // 一次性持久化脱离 Activity 父 Job 运行至完成：退出瞬间的最后一次设置切换也不能因
        // 作用域已取消而丢失；持续任务（start 读取、缓存清理）仍随 scope 取消停止。
        scope.launch(NonCancellable) {
            try {
                userDataStore.update(transform)
            } catch (cause: CancellationException) {
                throw cause
            } catch (_: Exception) {
                // 持久化失败不撤销本次会话已生效的选择
            }
        }
    }

    fun clearCache() {
        scope.launch {
            _cacheClearResult.value = try {
                cacheCleaner.clear()
                CacheClearResult.Cleared
            } catch (cause: CancellationException) {
                throw cause
            } catch (_: Exception) {
                CacheClearResult.Failed
            }
        }
    }
}
