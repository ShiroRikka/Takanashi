package com.github.shirorikka.takanashi.ui.settings

import com.github.shirorikka.takanashi.data.user.FakeSharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [LocalDataResetController] 行为测试：全部成功才冷重启；失败留在页面显示失败且可重试；
 * 运行中重复点击被忽略。
 */
class LocalDataResetControllerTest {

    private fun TestScope.resetter(
        rulePrefs: FakeSharedPreferences = FakeSharedPreferences(),
        userPrefs: FakeSharedPreferences = FakeSharedPreferences(),
        updatePrefs: FakeSharedPreferences = FakeSharedPreferences(),
        cancelUpdateDownload: suspend () -> Unit = {},
    ): LocalDataResetter = LocalDataResetter(
        userPrefs = userPrefs,
        rulePrefs = rulePrefs,
        updatePrefs = updatePrefs,
        stopCast = {},
        cancelUpdateDownload = cancelUpdateDownload,
        clearUpdateFiles = {},
        ioDispatcher = UnconfinedTestDispatcher(testScheduler),
    )

    private fun TestScope.controller(
        resetter: LocalDataResetter,
        restartApp: () -> Unit,
    ): LocalDataResetController = LocalDataResetController(
        resetter = resetter,
        restartApp = restartApp,
        scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
    )

    @Test
    fun successfulClearTriggersColdRestart() = runTest {
        var restarts = 0
        val controller = controller(resetter(), restartApp = { restarts++ })

        controller.clearAll()

        assertEquals(1, restarts)
    }

    @Test
    fun failedClearDoesNotRestartAndReportsFailedSoUserCanRetry() = runTest {
        var restarts = 0
        val failingRulePrefs = FakeSharedPreferences(
            initial = mapOf("installed_rules_json" to "[]"),
            commitResult = false,
        )
        val controller = controller(
            resetter = resetter(rulePrefs = failingRulePrefs),
            restartApp = { restarts++ },
        )

        controller.clearAll()
        assertEquals(LocalDataResetUiState.Failed, controller.state.value)
        assertEquals(0, restarts)

        // 修复失败原因后重试成功：冷重启一次
        failingRulePrefs.commitResult = true
        controller.clearAll()
        assertEquals(1, restarts)
    }

    @Test
    fun failedClearKeepsStateFailedUntilRetrySucceeds() = runTest {
        var restarts = 0
        val failingUpdate = FakeSharedPreferences(
            initial = mapOf("auto_check_enabled" to false),
            commitResult = false,
        )
        val controller = controller(
            resetter = resetter(updatePrefs = failingUpdate),
            restartApp = { restarts++ },
        )

        controller.clearAll()
        assertEquals(LocalDataResetUiState.Failed, controller.state.value)

        controller.clearAll()
        assertEquals(LocalDataResetUiState.Failed, controller.state.value)
        assertEquals(0, restarts)
    }

    @Test
    fun clearIgnoresRepeatedClicksWhileRunning() = runTest {
        var cancelCalls = 0
        var restarts = 0
        val controller = controller(
            resetter = resetter(cancelUpdateDownload = { cancelCalls++ }),
            restartApp = { restarts++ },
        )

        controller.clearAll()
        controller.clearAll()

        // 第一次成功即触发重启并保持 Running，第二次点击被忽略
        assertEquals(1, cancelCalls)
        assertEquals(1, restarts)
        assertFalse(controller.state.value == LocalDataResetUiState.Idle)
    }
}
