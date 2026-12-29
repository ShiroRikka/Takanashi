package com.github.shirorikka.takanashi.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [PlayerIconKind] / [PlayerIconSlot] 纯查表数据的断言（票 #87、规格 §2.2）：
 * 25 个矢量名、27 个落位、尺寸与装饰约定。
 */
class PlayerIconsTest {

    @Test
    fun kindTableCoversAll25VectorNames() {
        assertEquals(25, PlayerIconKind.entries.size)
        val expected = setOf(
            "arrow_back", "cast", "cast_connected", "settings", "play_arrow", "pause",
            "playlist_play", "skip_previous", "skip_next", "more_vert", "fullscreen", "fullscreen_exit",
            "lock_open", "lock", "close", "volume_up", "volume_off", "brightness_6", "speed", "check",
            "tv", "error", "refresh", "replay", "filter_alt",
        )
        assertEquals(expected, PlayerIconKind.entries.map { it.vectorName }.toSet())
        assertEquals(25, PlayerIconKind.entries.map { it.vectorName }.toSet().size)
    }

    @Test
    fun adjacentEpisodeKeysUseSkipVectors() {
        assertEquals("skip_previous", PlayerIconKind.SkipPrevious.vectorName)
        assertEquals("skip_next", PlayerIconKind.SkipNext.vectorName)
        assertEquals(PlayerIconKind.SkipPrevious, PlayerIconSlot.BottomBarPreviousEpisode.kind)
        assertEquals(PlayerIconKind.SkipNext, PlayerIconSlot.BottomBarNextEpisode.kind)
        assertEquals(20, PlayerIconSlot.BottomBarPreviousEpisode.defaultSizeDp)
        assertEquals(20, PlayerIconSlot.BottomBarNextEpisode.defaultSizeDp)
        assertFalse(PlayerIconSlot.BottomBarPreviousEpisode.decorative)
        assertFalse(PlayerIconSlot.BottomBarNextEpisode.decorative)
        assertEquals(PlayerIconArea.BottomBarLeft, PlayerIconSlot.BottomBarPreviousEpisode.area)
        assertEquals(PlayerIconArea.BottomBarLeft, PlayerIconSlot.BottomBarNextEpisode.area)
    }

    @Test
    fun fiveRiskNamesArePresent() {
        val names = PlayerIconKind.entries.map { it.vectorName }.toSet()
        listOf("playlist_play", "cast_connected", "speed", "brightness_6", "volume_off").forEach {
            assertTrue("missing $it", it in names)
        }
    }

    @Test
    fun slotTableHas27Slots() {
        assertEquals(27, PlayerIconSlot.entries.size)
    }

    @Test
    fun slotSizesMatchSpec() {
        assertEquals(20, PlayerIconSlot.TopBarBack.defaultSizeDp)
        assertEquals(15, PlayerIconSlot.SideLock.defaultSizeDp)
        assertEquals(18, PlayerIconSlot.PanelClose.defaultSizeDp)
        assertEquals(20, PlayerIconSlot.CastSheetDevice.defaultSizeDp)
        assertEquals(26, PlayerIconSlot.OverlayErrorBadge.defaultSizeDp)
        assertEquals(26, PlayerIconSlot.OverlayEndedBadge.defaultSizeDp)
        assertEquals(16, PlayerIconSlot.CastChipStop.defaultSizeDp)
        // 中央播放键按 0.48 × 直径计算，无固定 dp。
        assertEquals(0, PlayerIconSlot.CentralPlay.defaultSizeDp)
        assertEquals(0.48f, PlayerIconDefaults.CENTRAL_PLAY_GLYPH_RATIO, 0f)
    }

    @Test
    fun twoStateSlotsCarryAlternateKinds() {
        assertEquals(PlayerIconKind.Pause, PlayerIconSlot.BottomBarPlayPause.alternateKind)
        assertEquals(PlayerIconKind.FullscreenExit, PlayerIconSlot.BottomBarFullscreen.alternateKind)
        assertEquals(PlayerIconKind.Lock, PlayerIconSlot.SideLock.alternateKind)
        assertEquals(PlayerIconKind.VolumeOff, PlayerIconSlot.SettingsVolume.alternateKind)
        listOf(
            PlayerIconSlot.TopBarBack,
            PlayerIconSlot.CentralPlay,
            PlayerIconSlot.CastChipStop,
            PlayerIconSlot.BottomBarPreviousEpisode,
            PlayerIconSlot.BottomBarNextEpisode,
        ).forEach { assertNull(it.name, it.alternateKind) }
    }

    @Test
    fun pureIconKeysAreNotDecorativeButInlineIconsAre() {
        listOf(
            PlayerIconSlot.TopBarBack, PlayerIconSlot.TopBarCast, PlayerIconSlot.TopBarCastConnected,
            PlayerIconSlot.TopBarSettings, PlayerIconSlot.BottomBarPreviousEpisode,
            PlayerIconSlot.BottomBarPlayPause, PlayerIconSlot.BottomBarNextEpisode,
            PlayerIconSlot.BottomBarEpisodePanel, PlayerIconSlot.BottomBarMore,
            PlayerIconSlot.BottomBarFullscreen, PlayerIconSlot.SideLock,
            PlayerIconSlot.CentralPlay, PlayerIconSlot.PanelClose, PlayerIconSlot.CastChipStop,
        ).forEach { assertTrue(it.name, !it.decorative) }
        listOf(
            PlayerIconSlot.SettingsVolume, PlayerIconSlot.SettingsBrightness, PlayerIconSlot.MorePopupSpeed,
            PlayerIconSlot.MorePopupEpisodes, PlayerIconSlot.MorePopupCast, PlayerIconSlot.MorePopupSettings,
            PlayerIconSlot.MorePopupAdFilter,
            PlayerIconSlot.SpeedPopupCheck, PlayerIconSlot.CastSheetDevice, PlayerIconSlot.OverlayErrorBadge,
            PlayerIconSlot.OverlayRetry, PlayerIconSlot.OverlayReplayButton, PlayerIconSlot.OverlayEndedBadge,
        ).forEach { assertTrue(it.name, it.decorative) }
    }

    @Test
    fun drawableNameFollowsAndroidVariantConvention() {
        assertEquals(
            "materialsymbols_ic_playlist_play_rounded_filled",
            PlayerIconKind.PlaylistPlay.drawableName,
        )
        assertEquals("materialsymbols_ic_brightness_6_rounded_filled", PlayerIconKind.Brightness6.drawableName)
        PlayerIconKind.entries.forEach { assertNotNull(it.drawableName) }
    }
}
