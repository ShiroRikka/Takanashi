package com.github.shirorikka.takanashi.data.user

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 广告过滤全局开关的进程级单一真源（issue #142）。
 *
 * 生产由 [com.github.shirorikka.takanashi.TakanashiApplication] 用进程级作用域创建，
 * 在应用启动时只 [start] 一次，生命周期与进程一致、不随 Activity 重建更换实例。
 *
 * - [enabled] 初值为默认开启（[UserData.DEFAULT_AD_FILTER_ENABLED]）；
 * - [start] 从 [UserDataStore] 读一次并更新流；用户本次会话已手动切换过则迟到的旧值不覆盖；
 * - [setEnabled] 立即更新流并异步持久化 `adFilterEnabled`，持久化失败不撤销本次会话已生效的开关。
 *
 * 始终显式注入 [com.github.shirorikka.takanashi.ui.settings.SettingsController]、
 * [com.github.shirorikka.takanashi.ui.player.PlayerController] 与中转代理 provider，
 * 任一处切换后其他消费方同步看到新状态。
 */
class AdFilterPreference(
    private val userDataStore: UserDataStore,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {

    private val _enabled = MutableStateFlow(UserData.DEFAULT_AD_FILTER_ENABLED)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private var started = false

    /** 用户本次会话是否已手动切换过：冷启动迟到的持久化旧值不能覆盖新选择。 */
    @Volatile
    private var chosenByUser = false

    fun start() {
        if (started) return
        started = true
        scope.launch {
            val stored = try {
                userDataStore.read().adFilterEnabled
            } catch (cause: CancellationException) {
                throw cause
            } catch (_: Exception) {
                UserData.DEFAULT_AD_FILTER_ENABLED
            }
            if (chosenByUser) return@launch
            _enabled.value = stored
        }
    }

    fun setEnabled(enabled: Boolean) {
        chosenByUser = true
        _enabled.value = enabled
        scope.launch {
            try {
                userDataStore.update { it.copy(adFilterEnabled = enabled) }
            } catch (cause: CancellationException) {
                throw cause
            } catch (_: Exception) {
                // 持久化失败不撤销本次会话已生效的开关
            }
        }
    }
}
