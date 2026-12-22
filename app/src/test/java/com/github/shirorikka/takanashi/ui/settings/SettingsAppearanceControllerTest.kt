package com.github.shirorikka.takanashi.ui.settings

import com.github.shirorikka.takanashi.data.user.AdFilterPreference
import com.github.shirorikka.takanashi.data.user.InMemoryUserDataStore
import com.github.shirorikka.takanashi.data.user.SeedPreset
import com.github.shirorikka.takanashi.data.user.ThemeMode
import com.github.shirorikka.takanashi.data.user.UserData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsAppearanceControllerTest {

    private val cleaner = ImageCacheCleaner { }

    @Test
    fun appearanceSettersPersistAndReloadFromUserStore() = runTest {
        val store = InMemoryUserDataStore()
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = SettingsController(
            store,
            cleaner,
            scope,
            AdFilterPreference(store, scope),
        )
        controller.start()
        assertEquals(AppearanceUiState(), controller.appearance.value)

        controller.setThemeMode(ThemeMode.Dark)
        controller.setSeedPreset(SeedPreset.Violet)
        controller.setDynamicColor(true)
        controller.setOledOptimized(true)
        controller.setUseSystemFont(true)
        assertEquals(ThemeMode.Dark, controller.themeMode.value)
        assertEquals(SeedPreset.Violet, controller.appearance.value.seedPreset)
        assertTrue(controller.appearance.value.dynamicColor)
        assertTrue(controller.appearance.value.oledOptimized)
        assertTrue(controller.appearance.value.useSystemFont)
        val saved = store.read()
        assertEquals(ThemeMode.Dark, saved.themeMode)
        assertEquals("violet", saved.seedPresetId)
        assertTrue(saved.dynamicColor && saved.oledOptimized && saved.useSystemFont)

        val restored = SettingsController(
            store,
            cleaner,
            scope,
            AdFilterPreference(store, scope),
        )
        restored.start()
        assertEquals(ThemeMode.Dark, restored.appearance.value.themeMode)
        assertEquals(SeedPreset.Violet, restored.appearance.value.seedPreset)
        assertTrue(restored.appearance.value.dynamicColor)
        // 已保存的其他字段不受影响
        assertEquals(UserData.DEFAULT_EXACT_MATCH_ENABLED, saved.exactMatchEnabled)
        assertFalse(restored.appearance.value.themeMode == ThemeMode.System)
    }

    @Test
    fun storedInvalidSeedPresetFallsBackToDefaultInState() = runTest {
        val store = InMemoryUserDataStore(UserData(seedPresetId = "not-a-preset"))
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = SettingsController(
            store,
            cleaner,
            scope,
            AdFilterPreference(store, scope),
        )
        controller.start()
        assertEquals(SeedPreset.DEFAULT, controller.appearance.value.seedPreset)
    }
}
