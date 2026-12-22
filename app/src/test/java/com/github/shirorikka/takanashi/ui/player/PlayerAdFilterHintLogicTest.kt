package com.github.shirorikka.takanashi.ui.player

import com.github.shirorikka.takanashi.data.user.UserData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 广告过滤轻提示与停止投屏轻提示共用单一槽位的纯状态测试（issue #143，规格 §2.8）：
 * - 广告过滤提示设置计数并清空停止投屏提示；`count <= 0` 原样返回；
 * - 停止投屏提示出现时清空广告过滤提示；
 * - `dismissPlayerHint` 清空两者，单独的计时清除只清自己那一种；
 * - `setAdFilterEnabled` 只更新开关字段，默认开启。
 */
class PlayerAdFilterHintLogicTest {

    @Test
    fun defaultStateHasAdFilterEnabledAndNoHint() {
        val state = PlayerUiState()
        assertTrue(state.adFilterEnabled)
        assertEquals(UserData.DEFAULT_AD_FILTER_ENABLED, state.adFilterEnabled)
        assertNull(state.adFilterHint)
    }

    @Test
    fun showAdFilterHintSetsCountAndClearsCastStopHint() {
        val state = PlayerUiState(castStopHint = CastStopHint.Resumed)

        val shown = PlayerLogic.showAdFilterHint(state, count = 3)

        assertEquals(3, shown.adFilterHint)
        assertEquals(CastStopHint.None, shown.castStopHint)
    }

    @Test
    fun nonPositiveCountDoesNotShowHintOrClearExistingHints() {
        val castOnly = PlayerUiState(castStopHint = CastStopHint.CanResume)
        assertEquals(castOnly, PlayerLogic.showAdFilterHint(castOnly, count = 0))
        assertEquals(castOnly, PlayerLogic.showAdFilterHint(castOnly, count = -2))

        val alreadyShown = PlayerUiState(adFilterHint = 4)
        assertEquals(alreadyShown, PlayerLogic.showAdFilterHint(alreadyShown, count = 0))
    }

    @Test
    fun laterAdFilterHintReplacesEarlierCount() {
        val first = PlayerLogic.showAdFilterHint(PlayerUiState(), count = 2)
        val second = PlayerLogic.showAdFilterHint(first, count = 5)

        assertEquals(5, second.adFilterHint)
        assertEquals(CastStopHint.None, second.castStopHint)
    }

    @Test
    fun stoppingCastShowsCastHintAndClearsAdFilterHint() {
        val casting = PlayerUiState(
            castActive = true,
            wasPlayingBeforeCast = false,
            adFilterHint = 2,
        )

        val outcome = PlayerLogic.onCastActiveChanged(casting, castActive = false)

        assertEquals(CastStopHint.CanResume, outcome.state.castStopHint)
        assertNull(outcome.state.adFilterHint)
    }

    @Test
    fun startingCastClearsBothHints() {
        val state = PlayerUiState(
            castActive = false,
            castStopHint = CastStopHint.Resumed,
            adFilterHint = 3,
        )

        val outcome = PlayerLogic.onCastActiveChanged(state, castActive = true)

        assertEquals(CastStopHint.None, outcome.state.castStopHint)
        assertNull(outcome.state.adFilterHint)
    }

    @Test
    fun dismissPlayerHintClearsBothHints() {
        val state = PlayerUiState(castStopHint = CastStopHint.Resumed, adFilterHint = 2)

        val dismissed = PlayerLogic.dismissPlayerHint(state)

        assertEquals(CastStopHint.None, dismissed.castStopHint)
        assertNull(dismissed.adFilterHint)
    }

    @Test
    fun dismissPlayerHintOnEmptyStateIsNoOp() {
        val state = PlayerUiState()
        assertEquals(state, PlayerLogic.dismissPlayerHint(state))
    }

    @Test
    fun dismissCastStopHintLeavesAdFilterHintForItsOwnTimer() {
        val state = PlayerUiState(castStopHint = CastStopHint.Resumed, adFilterHint = 2)

        val dismissed = PlayerLogic.dismissCastStopHint(state)

        assertEquals(CastStopHint.None, dismissed.castStopHint)
        assertEquals(2, dismissed.adFilterHint)
    }

    @Test
    fun dismissAdFilterHintLeavesCastStopHintForItsOwnTimer() {
        val state = PlayerUiState(castStopHint = CastStopHint.CanResume, adFilterHint = 2)

        val dismissed = PlayerLogic.dismissAdFilterHint(state)

        assertNull(dismissed.adFilterHint)
        assertEquals(CastStopHint.CanResume, dismissed.castStopHint)

        val empty = PlayerUiState()
        assertEquals(empty, PlayerLogic.dismissAdFilterHint(empty))
    }

    @Test
    fun setAdFilterEnabledOnlyUpdatesFlag() {
        val state = PlayerUiState(castStopHint = CastStopHint.Resumed, adFilterHint = 2)

        val disabled = PlayerLogic.setAdFilterEnabled(state, enabled = false)

        assertFalse(disabled.adFilterEnabled)
        assertTrue(PlayerLogic.setAdFilterEnabled(disabled, enabled = true).adFilterEnabled)
        assertEquals(state.copy(adFilterEnabled = false), disabled)
    }
}
