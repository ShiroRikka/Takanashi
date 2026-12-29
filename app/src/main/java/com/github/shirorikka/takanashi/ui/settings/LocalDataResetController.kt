package com.github.shirorikka.takanashi.ui.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 「我的 → 危险操作 → 清除全部本地数据」的页面状态；成功时直接冷重启，无「已清除」提示状态。 */
sealed interface LocalDataResetUiState {
    /** 空闲，可点击清除。 */
    data object Idle : LocalDataResetUiState

    /** 正在执行清除与冷重启，忽略重复点击。 */
    data object Running : LocalDataResetUiState

    /** 任一步失败（已尽量收敛、不重启）；留在页面显示失败提示，可重试。 */
    data object Failed : LocalDataResetUiState
}

/**
 * 清除全部本地数据的页面控制器：调用注入的 [LocalDataResetter]，全部成功则触发
 * 注入的 [restartApp] 冷重启（规格 §4），任一步失败转为 [LocalDataResetUiState.Failed]
 * 留在页面提示重试。生产由 `MainActivity` 注入主线程作用域、进程级执行器与冷重启接缝。
 */
class LocalDataResetController(
    private val resetter: LocalDataResetter,
    private val restartApp: () -> Unit,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {

    private val _state = MutableStateFlow<LocalDataResetUiState>(LocalDataResetUiState.Idle)
    val state: StateFlow<LocalDataResetUiState> = _state.asStateFlow()

    /** 用户确认「清除并重启」：执行清除，全部成功则冷重启；失败则留在页面。 */
    fun clearAll() {
        if (_state.value == LocalDataResetUiState.Running) return
        _state.value = LocalDataResetUiState.Running
        scope.launch {
            when (resetter.clearAll()) {
                LocalDataResetResult.Cleared -> {
                    // 成功后立即冷重启进程，保持 Running 防止重启前被重复点击
                    restartApp()
                }
                is LocalDataResetResult.Failed -> _state.value = LocalDataResetUiState.Failed
            }
        }
    }
}
