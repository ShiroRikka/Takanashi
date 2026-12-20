package com.github.shirorikka.takanashi.ui.player

import com.github.shirorikka.takanashi.data.user.UserData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 播放控制层纯状态变换（[PlayerLogic]）的行为测试：倍速选项/规范化/展示文案、
 * 锁定与解锁、控制层显隐、进度范围收敛。全部为纯 JVM 逻辑，不依赖 ExoPlayer。
 */
class PlayerControlLogicTest {

    @Test
    fun speedMenuOffersExactlyTheSevenRequiredValuesInOrder() {
        assertEquals(
            listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f),
            UserData.PLAYER_SPEED_OPTIONS,
        )
    }

    @Test
    fun speedLabelsMatchTheMenuCopy() {
        assertEquals(
            listOf("0.5X", "0.75X", "1X", "1.25X", "1.5X", "1.75X", "2X"),
            UserData.PLAYER_SPEED_OPTIONS.map { PlayerLogic.speedLabel(it) },
        )
    }

    @Test
    fun invalidSpeedValuesFallBackToNormalSpeed() {
        val invalid = listOf(0f, -1f, 0.25f, 1.1f, 3.5f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
        invalid.forEach { raw ->
            assertEquals("raw=$raw", 1.0f, PlayerLogic.normalizeSpeed(raw))
        }
        UserData.PLAYER_SPEED_OPTIONS.forEach { option ->
            assertEquals(option, PlayerLogic.normalizeSpeed(option))
        }
    }

    @Test
    fun progressTimeIsFormattedAsMinutesAndSeconds() {
        assertEquals("00:00", PlayerLogic.formatTime(0))
        assertEquals("00:00", PlayerLogic.formatTime(-5_000))
        assertEquals("00:07", PlayerLogic.formatTime(7_999))
        assertEquals("01:05", PlayerLogic.formatTime(65_000))
        assertEquals("59:59", PlayerLogic.formatTime(3_599_000))
        assertEquals("1:01:01", PlayerLogic.formatTime(3_661_000))
    }

    @Test
    fun setSpeedStoresNormalizedSpeed() {
        val state = PlayerLogic.setSpeed(PlayerUiState(), 1.5f)
        assertEquals(1.5f, state.speed)

        val fallback = PlayerLogic.setSpeed(PlayerUiState(speed = 2.0f), -3f)
        assertEquals(1.0f, fallback.speed)
    }

    @Test
    fun lockingHidesNormalControlsButKeepsUnlockReachable() {
        val playing = PlayerUiState(controlsVisible = false, isPlaying = true)

        val locked = PlayerLogic.toggleLocked(playing)
        assertTrue(locked.locked)
        assertTrue(locked.controlsVisible) // 锁定后必须仍能看到解锁入口

        // 锁定时点击画面不切换控制层，自动隐藏也不隐藏解锁入口
        assertEquals(locked, PlayerLogic.toggleControls(locked))
        assertEquals(locked, PlayerLogic.hideControls(locked))

        val unlocked = PlayerLogic.toggleLocked(locked)
        assertFalse(unlocked.locked)
        assertTrue(unlocked.controlsVisible)
    }

    @Test
    fun toggleControlsHidesOnlyWhilePlayingOrCasting() {
        // 暂停且未投屏：单击不隐藏（保持可见）
        val pausedVisible = PlayerUiState(controlsVisible = true, isPlaying = false)
        assertEquals(pausedVisible, PlayerLogic.toggleControls(pausedVisible))
        // 控制层隐藏时单击仍显示
        val pausedHidden = pausedVisible.copy(controlsVisible = false)
        assertTrue(PlayerLogic.toggleControls(pausedHidden).controlsVisible)

        // 播放中：可见 → 隐藏；隐藏 → 显示
        val playingVisible = pausedVisible.copy(isPlaying = true)
        assertFalse(PlayerLogic.toggleControls(playingVisible).controlsVisible)
        val playingHidden = playingVisible.copy(controlsVisible = false)
        assertTrue(PlayerLogic.toggleControls(playingHidden).controlsVisible)

        // 投屏中（本地播放器暂停）等价播放中：可隐藏 / 可唤出
        val castingVisible = pausedVisible.copy(castActive = true)
        assertFalse(PlayerLogic.toggleControls(castingVisible).controlsVisible)
        val castingHidden = castingVisible.copy(controlsVisible = false)
        assertTrue(PlayerLogic.toggleControls(castingHidden).controlsVisible)

        // 正常显隐仍通过 hideControls / showControls
        assertFalse(PlayerLogic.hideControls(playingVisible).controlsVisible)
        assertTrue(PlayerLogic.showControls(playingHidden).controlsVisible)
    }

    @Test
    fun hideControlsRejectedWhileLocked() {
        val locked = PlayerUiState(locked = true, controlsVisible = true)
        assertEquals(locked, PlayerLogic.hideControls(locked))
        // 悬浮面板展开时同样拒绝隐藏（自动隐藏计时暂停）
        val panel = PlayerUiState(panelVisible = true, controlsVisible = true)
        assertEquals(panel, PlayerLogic.hideControls(panel))
    }

    @Test
    fun progressIsClampedToDurationAndNonNegative() {
        val state = PlayerUiState(durationMs = 10_000)

        val inside = PlayerLogic.withProgress(state, positionMs = 4_200, durationMs = 10_000)
        assertEquals(4_200, inside.positionMs)
        assertEquals(10_000, inside.durationMs)

        val beyond = PlayerLogic.withProgress(state, positionMs = 99_000, durationMs = 10_000)
        assertEquals(10_000, beyond.positionMs)

        val negative = PlayerLogic.withProgress(state, positionMs = -50, durationMs = 10_000)
        assertEquals(0, negative.positionMs)

        val unknownDuration = PlayerLogic.withProgress(state, positionMs = 3_000, durationMs = -1)
        assertEquals(0, unknownDuration.durationMs)
        assertEquals(3_000, unknownDuration.positionMs)
    }

    @Test
    fun openingPanelKeepsControlsVisibleAndPausesAutoHide() {
        val hidden = PlayerUiState(controlsVisible = false, isPlaying = true)

        val opened = PlayerLogic.openPanel(hidden)

        assertTrue(opened.panelVisible)
        assertTrue(opened.controlsVisible) // 面板打开时控制层不能被隐藏
        // 面板打开期间，自动隐藏与单击画面都不能把控制层藏掉
        assertEquals(opened, PlayerLogic.hideControls(opened))
        assertEquals(opened, PlayerLogic.hideControls(opened).let(PlayerLogic::toggleControls))
        assertEquals(opened, PlayerLogic.toggleControls(opened))

        val closed = PlayerLogic.closePanel(opened)
        assertFalse(closed.panelVisible)
        assertTrue(closed.controlsVisible) // 关闭面板不隐藏控制层，自动隐藏计时重新开始
        assertFalse(PlayerLogic.hideControls(closed).controlsVisible) // 之后正常自动隐藏
    }

    @Test
    fun togglePanelOpensAndCloses() {
        val opened = PlayerLogic.togglePanel(PlayerUiState(controlsVisible = true))
        assertTrue(opened.panelVisible)
        assertTrue(opened.controlsVisible)

        val closed = PlayerLogic.togglePanel(opened)
        assertFalse(closed.panelVisible)
    }

    @Test
    fun lockedStateCannotOpenPanelAndLockingClosesOpenPanel() {
        val locked = PlayerUiState(locked = true)
        assertEquals(locked, PlayerLogic.openPanel(locked))
        assertEquals(locked, PlayerLogic.togglePanel(locked))

        val opened = PlayerLogic.openPanel(PlayerUiState())
        val afterLock = PlayerLogic.toggleLocked(opened)
        assertTrue(afterLock.locked)
        assertFalse(afterLock.panelVisible) // 锁定只保留解锁与返回
        assertTrue(afterLock.controlsVisible)
    }

    @Test
    fun fromDefaultsToInlinePhase() {
        assertEquals(PlayerPhase.Inline, PlayerUiState().phase)
        assertEquals(PlayerPhase.Inline, PlayerUiState.from(lines()).phase)
        assertFalse(PlayerUiState.from(lines()).manualPortraitHold)
    }

    @Test
    fun setVolumeWritesAndClampsVolume() {
        assertEquals(0.4f, PlayerLogic.setVolume(PlayerUiState(), 0.4f).volume, 0f)
        assertEquals(1f, PlayerLogic.setVolume(PlayerUiState(), 1.5f).volume, 0f)
        assertEquals(0f, PlayerLogic.setVolume(PlayerUiState(), -0.2f).volume, 0f)
        // 非法 NaN 保留原音量，不写入 NaN
        val existing = PlayerUiState(volume = 0.6f)
        assertEquals(0.6f, PlayerLogic.setVolume(existing, Float.NaN).volume, 0f)
    }

    @Test
    fun setBrightnessWritesAndKeepsNaNSentinel() {
        val initial = PlayerUiState()
        assertTrue(initial.brightness.isNaN()) // 默认未调过 = 跟随系统
        assertEquals(0.6f, PlayerLogic.setBrightness(initial, 0.6f).brightness, 0f)
        assertEquals(1f, PlayerLogic.setBrightness(initial, 1.4f).brightness, 0f)
        assertEquals(
            PlayerGestureLogic.MIN_BRIGHTNESS,
            PlayerLogic.setBrightness(initial, 0.001f).brightness,
            0f,
        )
        assertTrue(PlayerLogic.setBrightness(PlayerUiState(brightness = 0.6f), Float.NaN).brightness.isNaN())
    }

    @Test
    fun panelOpenDisablesPlayerGestures() {
        assertFalse(PlayerGestureLogic.gesturesAllowed(PlayerUiState(panelVisible = true)))
    }

    @Test
    fun switchingLineOrRetryingClearsStaleProgress() {
        val state = PlayerUiState.from(lines())
            .copy(isPlaying = true, durationMs = 60_000, positionMs = 30_000, playbackEnded = true)

        val retried = PlayerLogic.retryAndSwitchLine(state)
        assertEquals(0, retried.positionMs)
        assertEquals(0, retried.durationMs)
        assertFalse(retried.isPlaying)
        assertFalse(retried.playbackEnded)
    }

    private fun lines() = listOf(
        com.github.shirorikka.takanashi.data.detail.PlayLine(
            name = "线路1",
            episodes = listOf(com.github.shirorikka.takanashi.data.detail.Episode("第01集", "https://a/1.m3u8")),
        ),
        com.github.shirorikka.takanashi.data.detail.PlayLine(
            name = "线路2",
            episodes = listOf(com.github.shirorikka.takanashi.data.detail.Episode("第01集", "https://b/1.m3u8")),
        ),
    )
}
