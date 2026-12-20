package com.github.shirorikka.takanashi.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 播放页控制层派生谓词与几何纯函数（[PlayerChromePolicy]，规格 §1 / §4 / §5.7 / §9.1 / §10.1）。
 */
class PlayerChromePolicyTest {

    private fun assertOverflow(
        widthDp: Int,
        speed: Boolean,
        episodes: Boolean,
        cast: Boolean,
        settings: Boolean,
    ) {
        val overflow = PlayerChromePolicy.resolveOverflow(widthDp)
        assertEquals(
            "width=$widthDp",
            PlayerOverflow(
                speedInMore = speed,
                episodesInMore = episodes,
                castInMore = cast,
                settingsInMore = settings,
            ),
            overflow,
        )
        assertEquals(
            "moreVisible width=$widthDp",
            speed || episodes || cast || settings,
            overflow.moreVisible,
        )
    }

    @Test
    fun resolveOverflowTypicalWidths() {
        // 320dp：底栏倍速+选集迁入更多，顶栏投屏/设置不迁
        assertOverflow(320, speed = true, episodes = true, cast = false, settings = false)
        // 360 / 411 / 480：全部不迁，无更多键
        assertOverflow(360, speed = false, episodes = false, cast = false, settings = false)
        assertOverflow(411, speed = false, episodes = false, cast = false, settings = false)
        assertOverflow(480, speed = false, episodes = false, cast = false, settings = false)
    }

    @Test
    fun resolveOverflowUsesStrictLessThanBreakpoints() {
        // 底栏倍速断点 350：349 迁入，350 不迁
        assertOverflow(349, speed = true, episodes = false, cast = false, settings = false)
        assertOverflow(350, speed = false, episodes = false, cast = false, settings = false)
        // 底栏选集断点 330：329 迁入，330 不迁（倍速仍因 <350 迁入）
        assertOverflow(329, speed = true, episodes = true, cast = false, settings = false)
        assertOverflow(330, speed = true, episodes = false, cast = false, settings = false)
        // 顶栏投屏断点 300：299 迁入，300 不迁
        assertOverflow(299, speed = true, episodes = true, cast = true, settings = false)
        assertOverflow(300, speed = true, episodes = true, cast = false, settings = false)
        // 顶栏设置断点 270：269 迁入，270 不迁
        assertOverflow(269, speed = true, episodes = true, cast = true, settings = true)
        assertOverflow(270, speed = true, episodes = true, cast = true, settings = false)
    }

    @Test
    fun resolveOverflowNeverMovesFullscreenOrBack() {
        // 最窄屏只迁入可迁的四项（倍速/选集/投屏/设置）；全屏与返回不在溢出模型中，永不迁出
        val narrowest = PlayerChromePolicy.resolveOverflow(120)
        assertEquals(
            PlayerOverflow(
                speedInMore = true,
                episodesInMore = true,
                castInMore = true,
                settingsInMore = true,
            ),
            narrowest,
        )
        assertTrue(narrowest.moreVisible)
    }

    @Test
    fun resolvePanelMaxHeightIsAboutSeventyPercentRounded() {
        assertEquals(280, PlayerChromePolicy.resolvePanelMaxHeightDp(400))
        assertEquals(700, PlayerChromePolicy.resolvePanelMaxHeightDp(1000))
        // 非整除四舍五入：395 * 0.7 = 276.5 -> 277；401 * 0.7 = 280.7 -> 281
        assertEquals(277, PlayerChromePolicy.resolvePanelMaxHeightDp(395))
        assertEquals(281, PlayerChromePolicy.resolvePanelMaxHeightDp(401))
    }

    @Test
    fun resolvePanelWidthUsesLandscapeAndPortraitCaps() {
        // 横屏：min(屏宽/2, 360)
        assertEquals(360, PlayerChromePolicy.resolvePanelWidthDp(800, isLandscape = true))
        assertEquals(300, PlayerChromePolicy.resolvePanelWidthDp(600, isLandscape = true))
        // 竖屏：min(屏宽, 400)
        assertEquals(390, PlayerChromePolicy.resolvePanelWidthDp(390, isLandscape = false))
        assertEquals(400, PlayerChromePolicy.resolvePanelWidthDp(480, isLandscape = false))
    }

    @Test
    fun centralPlayKeyShowsOnlyWhenPausedAndUnobstructed() {
        // 暂停显示
        assertTrue(PlayerChromePolicy.shouldShowCentralPlayKey(false, false, false, false, false))
        // 播放中隐藏
        assertFalse(PlayerChromePolicy.shouldShowCentralPlayKey(true, false, false, false, false))
        // 投屏中隐藏
        assertFalse(PlayerChromePolicy.shouldShowCentralPlayKey(false, true, false, false, false))
        // 锁定隐藏
        assertFalse(PlayerChromePolicy.shouldShowCentralPlayKey(false, false, true, false, false))
        // 手势 HUD 可见隐藏
        assertFalse(PlayerChromePolicy.shouldShowCentralPlayKey(false, false, false, true, false))
        // 覆盖层可见隐藏
        assertFalse(PlayerChromePolicy.shouldShowCentralPlayKey(false, false, false, false, true))
    }

    @Test
    fun bottomPlayKeyHiddenOnlyWhileCasting() {
        assertFalse(PlayerChromePolicy.shouldShowBottomPlayKey(castActive = true))
        // 停止投屏后恢复存在
        assertTrue(PlayerChromePolicy.shouldShowBottomPlayKey(castActive = false))
    }

    @Test
    fun bufferingRespectsFirstFrameLockCastAndOverlay() {
        // 正常缓冲且已渲染首帧：显示
        assertTrue(PlayerChromePolicy.shouldShowBuffering(true, true, false, false, false))
        // 未渲染首帧前不显示
        assertFalse(PlayerChromePolicy.shouldShowBuffering(true, false, false, false, false))
        // 未缓冲不显示
        assertFalse(PlayerChromePolicy.shouldShowBuffering(false, true, false, false, false))
        // 锁定不显示
        assertFalse(PlayerChromePolicy.shouldShowBuffering(true, true, true, false, false))
        // 投屏中不显示
        assertFalse(PlayerChromePolicy.shouldShowBuffering(true, true, false, true, false))
        // 覆盖层不显示
        assertFalse(PlayerChromePolicy.shouldShowBuffering(true, true, false, false, true))
    }

    @Test
    fun persistentProgressBarShowsOnlyWhenChromeHiddenAndUnobstructed() {
        // 控制层隐藏且未投屏/未锁定/无覆盖层：画
        assertTrue(PlayerChromePolicy.shouldShowPersistentProgressBar(false, false, false, false))
        // 控制层可见不画
        assertFalse(PlayerChromePolicy.shouldShowPersistentProgressBar(true, false, false, false))
        // 投屏中不画
        assertFalse(PlayerChromePolicy.shouldShowPersistentProgressBar(false, true, false, false))
        // 停止投屏后恢复
        assertTrue(PlayerChromePolicy.shouldShowPersistentProgressBar(false, false, false, false))
        // 锁定不画
        assertFalse(PlayerChromePolicy.shouldShowPersistentProgressBar(false, false, true, false))
        // 覆盖层不画
        assertFalse(PlayerChromePolicy.shouldShowPersistentProgressBar(false, false, false, true))
    }

    @Test
    fun castChipShowsWithChromeAndRespectsLockSheetOverlay() {
        // 正常投屏显示
        assertTrue(PlayerChromePolicy.shouldShowCastChip(true, true, false, false, false))
        // 锁定隐藏
        assertFalse(PlayerChromePolicy.shouldShowCastChip(true, true, true, false, false))
        // 三态覆盖层隐藏
        assertFalse(PlayerChromePolicy.shouldShowCastChip(true, true, false, false, true))
        // 投屏 Sheet 展开隐藏
        assertFalse(PlayerChromePolicy.shouldShowCastChip(true, true, false, true, false))
        // 设置浮层保留（控制层保持可见）
        assertTrue(PlayerChromePolicy.shouldShowCastChip(true, true, false, false, false))
        // 右侧栏保留（控制层保持可见）
        assertTrue(PlayerChromePolicy.shouldShowCastChip(true, true, false, false, false))
        // 缓冲保留（随控制层显隐）
        assertTrue(PlayerChromePolicy.shouldShowCastChip(true, true, false, false, false))
        // 控制层隐藏即隐（随 chrome 显隐）
        assertFalse(PlayerChromePolicy.shouldShowCastChip(true, false, false, false, false))
        // 未投屏不显示
        assertFalse(PlayerChromePolicy.shouldShowCastChip(false, true, false, false, false))
    }

    @Test
    fun castStopHintShowsForActiveHintsUnlessLockedOrOverlay() {
        assertTrue(PlayerChromePolicy.shouldShowCastStopHint(CastStopHint.Resumed, false, false))
        assertTrue(PlayerChromePolicy.shouldShowCastStopHint(CastStopHint.CanResume, false, false))
        assertFalse(PlayerChromePolicy.shouldShowCastStopHint(CastStopHint.None, false, false))
        assertFalse(PlayerChromePolicy.shouldShowCastStopHint(CastStopHint.Resumed, true, false))
        assertFalse(PlayerChromePolicy.shouldShowCastStopHint(CastStopHint.CanResume, false, true))
    }

    @Test
    fun resolveEndedCopySelectsTitleAndHintBranch() {
        // 最后一集：末集标题 + 末集说明（优先于自动下一集开关）
        assertEquals(
            EndedCopy(EndedTitleCopy.LastEpisode, EndedHintCopy.LastEpisode),
            PlayerChromePolicy.resolveEndedCopy(isLastEpisode = true, autoNextEpisode = true),
        )
        assertEquals(
            EndedCopy(EndedTitleCopy.LastEpisode, EndedHintCopy.LastEpisode),
            PlayerChromePolicy.resolveEndedCopy(isLastEpisode = true, autoNextEpisode = false),
        )
        // 非最后一集但关闭自动下一集
        assertEquals(
            EndedCopy(EndedTitleCopy.Normal, EndedHintCopy.AutoNextOff),
            PlayerChromePolicy.resolveEndedCopy(isLastEpisode = false, autoNextEpisode = false),
        )
        // 普通分支
        assertEquals(
            EndedCopy(EndedTitleCopy.Normal, EndedHintCopy.Normal),
            PlayerChromePolicy.resolveEndedCopy(isLastEpisode = false, autoNextEpisode = true),
        )
    }

    @Test
    fun topLevelPolicyFunctionsUseSameRules() {
        assertEquals(PlayerChromePolicy.resolveOverflow(320), resolveOverflow(320))
        assertEquals(280, resolvePanelMaxHeightDp(400))
        assertEquals(360, resolvePanelWidthDp(800, isLandscape = true))
        assertTrue(shouldShowCentralPlayKey(false, false, false, false, false))
        assertFalse(shouldShowBottomPlayKey(true))
        assertTrue(shouldShowBuffering(true, true, false, false, false))
        assertTrue(shouldShowPersistentProgressBar(false, false, false, false))
        assertTrue(shouldShowCastChip(true, true, false, false, false))
        assertTrue(shouldShowCastStopHint(CastStopHint.Resumed, false, false))
        assertEquals(
            EndedCopy(EndedTitleCopy.Normal, EndedHintCopy.Normal),
            resolveEndedCopy(false, true),
        )
    }
}
