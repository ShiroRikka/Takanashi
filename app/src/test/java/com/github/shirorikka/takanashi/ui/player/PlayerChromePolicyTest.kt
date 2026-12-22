package com.github.shirorikka.takanashi.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 播放页控制层派生谓词与几何纯函数（`kt`，规格 §1 / §4 / §5.7 / §9.1 / §10.1）。
 */
class PlayerChromePolicyTest {

    private fun assertOverflow(
        widthDp: Int,
        speed: Boolean,
        episodes: Boolean,
        cast: Boolean,
        settings: Boolean,
    ) {
        val overflow = resolveOverflow(widthDp)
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
        val narrowest = resolveOverflow(120)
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
        assertEquals(280, resolvePanelMaxHeightDp(400))
        assertEquals(700, resolvePanelMaxHeightDp(1000))
        // 非整除四舍五入：395 * 0.7 = 276.5 -> 277；401 * 0.7 = 280.7 -> 281
        assertEquals(277, resolvePanelMaxHeightDp(395))
        assertEquals(281, resolvePanelMaxHeightDp(401))
    }

    @Test
    fun resolvePanelWidthUsesLandscapeAndPortraitCaps() {
        // 横屏：min(屏宽/2, 360)
        assertEquals(360, resolvePanelWidthDp(800, isLandscape = true))
        assertEquals(300, resolvePanelWidthDp(600, isLandscape = true))
        // 竖屏：min(屏宽, 400)
        assertEquals(390, resolvePanelWidthDp(390, isLandscape = false))
        assertEquals(400, resolvePanelWidthDp(480, isLandscape = false))
    }

    @Test
    fun centralPlayKeyShowsOnlyWhenPausedAndUnobstructed() {
        // 暂停显示
        assertTrue(shouldShowCentralPlayKey(false, false, false, false, false))
        // 播放中隐藏
        assertFalse(shouldShowCentralPlayKey(true, false, false, false, false))
        // 投屏中隐藏
        assertFalse(shouldShowCentralPlayKey(false, true, false, false, false))
        // 锁定隐藏
        assertFalse(shouldShowCentralPlayKey(false, false, true, false, false))
        // 手势 HUD 可见隐藏
        assertFalse(shouldShowCentralPlayKey(false, false, false, true, false))
        // 覆盖层可见隐藏
        assertFalse(shouldShowCentralPlayKey(false, false, false, false, true))
    }

    @Test
    fun bottomPlayKeyHiddenOnlyWhileCasting() {
        assertFalse(shouldShowBottomPlayKey(castActive = true))
        // 停止投屏后恢复存在
        assertTrue(shouldShowBottomPlayKey(castActive = false))
    }

    @Test
    fun bufferingRespectsFirstFrameLockCastAndOverlay() {
        // 正常缓冲且已渲染首帧：显示
        assertTrue(shouldShowBuffering(true, true, false, false, false))
        // 未渲染首帧前不显示
        assertFalse(shouldShowBuffering(true, false, false, false, false))
        // 未缓冲不显示
        assertFalse(shouldShowBuffering(false, true, false, false, false))
        // 锁定不显示
        assertFalse(shouldShowBuffering(true, true, true, false, false))
        // 投屏中不显示
        assertFalse(shouldShowBuffering(true, true, false, true, false))
        // 覆盖层不显示
        assertFalse(shouldShowBuffering(true, true, false, false, true))
    }

    @Test
    fun persistentProgressBarShowsOnlyWhenChromeHiddenAndUnobstructed() {
        // 控制层隐藏且未投屏/未锁定/无覆盖层：画
        assertTrue(shouldShowPersistentProgressBar(false, false, false, false))
        // 控制层可见不画
        assertFalse(shouldShowPersistentProgressBar(true, false, false, false))
        // 投屏中不画
        assertFalse(shouldShowPersistentProgressBar(false, true, false, false))
        // 停止投屏后恢复
        assertTrue(shouldShowPersistentProgressBar(false, false, false, false))
        // 锁定不画
        assertFalse(shouldShowPersistentProgressBar(false, false, true, false))
        // 覆盖层不画
        assertFalse(shouldShowPersistentProgressBar(false, false, false, true))
    }

    @Test
    fun castChipShowsWithChromeAndRespectsLockSheetOverlay() {
        // 正常投屏显示
        assertTrue(shouldShowCastChip(true, true, false, false, false))
        // 锁定隐藏
        assertFalse(shouldShowCastChip(true, true, true, false, false))
        // 三态覆盖层隐藏
        assertFalse(shouldShowCastChip(true, true, false, false, true))
        // 投屏 Sheet 展开隐藏
        assertFalse(shouldShowCastChip(true, true, false, true, false))
        // 设置/选集/倍速/更多浮层、右侧栏与缓冲均不改变 controlsVisible，
        // 因而仍由「正常投屏显示」一例覆盖保留语义；这里补一例阻塞项叠加仍隐藏。
        assertFalse(shouldShowCastChip(true, true, true, true, false))
        // 控制层隐藏即隐（随 chrome 显隐）
        assertFalse(shouldShowCastChip(true, false, false, false, false))
        // 未投屏不显示
        assertFalse(shouldShowCastChip(false, true, false, false, false))
    }

    @Test
    fun castStopHintShowsForActiveHintsUnlessLockedOrOverlay() {
        assertTrue(shouldShowCastStopHint(CastStopHint.Resumed, false, false))
        assertTrue(shouldShowCastStopHint(CastStopHint.CanResume, false, false))
        assertFalse(shouldShowCastStopHint(CastStopHint.None, false, false))
        assertFalse(shouldShowCastStopHint(CastStopHint.Resumed, true, false))
        assertFalse(shouldShowCastStopHint(CastStopHint.CanResume, false, true))
    }

    @Test
    fun playerHintShowsForAnyHintUnlessLockedOrOverlay() {
        // 任一提示（停止投屏 / 广告过滤计数）且未锁定、无覆盖层
        assertTrue(shouldShowPlayerHint(CastStopHint.Resumed, null, false, false))
        assertTrue(shouldShowPlayerHint(CastStopHint.CanResume, null, false, false))
        assertTrue(shouldShowPlayerHint(CastStopHint.None, 3, false, false))
        assertTrue(shouldShowPlayerHint(CastStopHint.Resumed, 3, false, false))
        // 无任何提示不显示
        assertFalse(shouldShowPlayerHint(CastStopHint.None, null, false, false))
        // 锁定隐藏
        assertFalse(shouldShowPlayerHint(CastStopHint.Resumed, null, true, false))
        assertFalse(shouldShowPlayerHint(CastStopHint.None, 3, true, false))
        // 覆盖层隐藏
        assertFalse(shouldShowPlayerHint(CastStopHint.Resumed, null, false, true))
        assertFalse(shouldShowPlayerHint(CastStopHint.None, 3, false, true))
        assertFalse(shouldShowPlayerHint(CastStopHint.Resumed, 3, false, true))
    }

    @Test
    fun resolveEndedCopySelectsTitleAndHintBranch() {
        // 最后一集：末集标题 + 末集说明（优先于自动下一集开关）
        assertEquals(
            EndedCopy(EndedTitleCopy.LastEpisode, EndedHintCopy.LastEpisode),
            resolveEndedCopy(isLastEpisode = true, autoNextEpisode = true),
        )
        assertEquals(
            EndedCopy(EndedTitleCopy.LastEpisode, EndedHintCopy.LastEpisode),
            resolveEndedCopy(isLastEpisode = true, autoNextEpisode = false),
        )
        // 非最后一集但关闭自动下一集
        assertEquals(
            EndedCopy(EndedTitleCopy.Normal, EndedHintCopy.AutoNextOff),
            resolveEndedCopy(isLastEpisode = false, autoNextEpisode = false),
        )
        // 普通分支
        assertEquals(
            EndedCopy(EndedTitleCopy.Normal, EndedHintCopy.Normal),
            resolveEndedCopy(isLastEpisode = false, autoNextEpisode = true),
        )
    }
}
