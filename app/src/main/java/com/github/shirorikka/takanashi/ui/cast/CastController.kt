package com.github.shirorikka.takanashi.ui.cast

import com.github.shirorikka.takanashi.data.cast.CastDevice
import com.github.shirorikka.takanashi.data.cast.DlnaCastApi
import com.github.shirorikka.takanashi.data.cast.RelayProxy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

/**
 * 投屏状态持有者：持有 [CastUiState]，把"打开面板 / 选择设备 / 切换模式 /
 * 停止投屏"翻译成 [CastLogic] 的状态变化并调用 [DlnaCastApi] 与 [RelayProxy]。
 *
 * 生产接线在 `TakanashiApplication` 中以进程级作用域构造并持有，装配进程级
 * [DlnaCastApi]（jUPnP 控制点）与 [RelayProxy] 单例；Activity 旋转/重建不重建控制器，
 * 投屏状态不丢失。
 *
 * 播放页通过 [onMediaChanged] 把当前线路的地址喂进来；本类不读播放器状态，
 * 与 [com.github.shirorikka.takanashi.ui.player.PlayerController] 各管一件事。
 */
class CastController(
    private val castApi: DlnaCastApi,
    private val relayProxy: RelayProxy,
    // 投屏请求不该随离开播放页而中断：生产由 TakanashiApplication 注入进程级作用域；测试可注入
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val discoveryTimeoutMillis: Long = DISCOVERY_TIMEOUT_MILLIS,
) {

    private val _state = MutableStateFlow(CastUiState())
    val state: StateFlow<CastUiState> = _state.asStateFlow()

    /**
     * 中转投屏代理侧广告过滤结果（删除的广告分片数，恒 > 0）：
     * 每次投屏会话（每次 [castRelay]）内只上报首次 `count > 0`，经控制器自身
     * [scope] 发出；无订阅者时值会被丢弃（播放页控制器构造即收集）。
     */
    private val _adFilteredEvents = MutableSharedFlow<Int>(extraBufferCapacity = 1)
    val adFilteredEvents: SharedFlow<Int> = _adFilteredEvents.asSharedFlow()

    private var discoverJob: Job? = null
    private var castJob: Job? = null
    private var stopJob: Job? = null

    /**
     * 正在进行的协议栈空闲释放（close() 的 idle，或 stop() 之后等 stop 完成再 idle）。
     * open()/castTo() 开始前会取消并等待它结束，保证旧的 idle 不会晚于新的
     * ensureEnabled 执行而把路由器禁用；stop 通知本身不被取消。
     */
    private var idleJob: Job? = null

    /**
     * 播放页切换线路/集后同步当前媒体。投出中的地址不受影响：电视上仍在放
     * 旧线路，UI 据 [CastUiState.needsRecast] 提示用户重新投屏。
     */
    fun onMediaChanged(mediaUrl: String?, title: String?) {
        _state.update { CastLogic.mediaChanged(it, mediaUrl, title) }
    }

    /** 点开投屏入口（也用于"重新投屏"/"重新搜索"）：展开面板并发现设备。 */
    fun open() {
        _state.update { CastLogic.open(it) }
        if (!_state.value.canCast) return
        discoverJob?.cancel()
        discoverJob = scope.launch {
            cancelPendingIdle()
            var latest: List<CastDevice> = emptyList()
            try {
                castApi.discover(discoveryTimeoutMillis).collect { devices ->
                    latest = devices
                    _state.update { CastLogic.discoveryUpdated(it, devices) }
                }
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: Exception) {
                // 任何发现失败都按"未发现设备"提示用户检查网络（真实原因由协议层记日志），
                // 不让异常冒到 UI；已收到的设备保留，不因后续失败清空。
            }
            coroutineContext.ensureActive()
            _state.update { CastLogic.discovered(it, latest) }
        }
    }

    /** 收起面板：已投出的电视继续播放；没有已投出的电视时释放协议栈进入空闲。 */
    fun close() {
        discoverJob?.cancel()
        discoverJob = null
        _state.update { CastLogic.close(it) }
        // 刚 stop() 过的设备已无投出，等 stop 通知完成后由空闲任务释放协议栈
        if (!_state.value.castConnected) idleProtocolStack(after = stopJob)
    }

    /** 用户切换投屏方式：直投或中转投屏，只影响下一次投屏。 */
    fun selectMode(mode: CastMode) {
        _state.update { CastLogic.selectMode(it, mode) }
    }

    /** 选择一台设备投出当前集的地址；按当前选择的投屏方式走直投或中转。 */
    fun castTo(device: CastDevice) {
        val url = _state.value.mediaUrl ?: return
        val title = _state.value.title
        val mode = _state.value.mode
        if (mode == null) {
            // 未选方式不发起投屏：只提示先选择投屏方式，不进入 casting、不调 DLNA/代理
            _state.update { CastLogic.modeUnselected(it) }
            return
        }
        castJob?.cancel()
        _state.update { CastLogic.castStarted(it, device) }
        castJob = scope.launch {
            cancelPendingIdle()
            when (mode) {
                CastMode.Direct -> castDirect(device, url, title)
                CastMode.Relay -> castRelay(device, url, title)
            }
        }
    }

    /** 把 [url] 推给 [device]；网络异常按"设备没接受"处理，不崩到 UI。 */
    private suspend fun push(device: CastDevice, url: String, title: String?): Boolean = try {
        castApi.cast(device, url, title)
    } catch (cause: CancellationException) {
        throw cause
    } catch (cause: Exception) {
        false
    }

    /** 直投：把播放源原地址交给电视自己拉流。 */
    private suspend fun castDirect(device: CastDevice, url: String, title: String?) {
        coroutineContext.ensureActive()
        val accepted = push(device, url, title)
        // 投屏请求可能已被新的 castTo/stop 取消：别再覆盖更新的状态
        coroutineContext.ensureActive()
        if (!accepted) {
            _state.update { CastLogic.castFailed(it) }
            return
        }
        // 直投成功后停掉仍在跑的中转代理与前台服务（没有时是空操作）：
        // 包括已投出的是中转、或上一次中转请求被取消后残留的代理
        relayProxy.stop()
        _state.update { CastLogic.castSucceeded(it, device, url) }
    }

    /**
     * 中转投屏：先让本机代理换出局域网可拉地址，再把代理地址推给电视。
     * 搜索与详情不走这里，仅播放流经过代理。
     */
    private suspend fun castRelay(device: CastDevice, url: String, title: String?) {
        coroutineContext.ensureActive()
        // 本次投屏会话的广告过滤上报门：代理工作线程回调可能多次/并发，只转发首次 count > 0，
        // 再经自身 scope 切回并发出（重新投屏是新的 castRelay 调用，可再次上报一次）
        val reported = AtomicBoolean(false)
        val proxiedUrl = try {
            relayProxy.proxyUrlFor(url) { count ->
                if (count > 0 && reported.compareAndSet(false, true)) {
                    scope.launch { _adFilteredEvents.emit(count) }
                }
            }
        } catch (cause: CancellationException) {
            throw cause
        } catch (cause: Exception) {
            null
        }
        coroutineContext.ensureActive()
        if (proxiedUrl == null) {
            _state.update { CastLogic.relayUnavailable(it) }
            return
        }
        val accepted = push(device, proxiedUrl, title)
        coroutineContext.ensureActive()
        if (accepted) {
            _state.update {
                CastLogic.castSucceeded(
                    state = it,
                    device = device,
                    url = proxiedUrl,
                    mode = CastMode.Relay,
                    sourceUrl = url,
                )
            }
        } else {
            // 没有仍在进行的旧中转投屏时停掉代理与前台服务，不留后台
            if (_state.value.active?.mode != CastMode.Relay) relayProxy.stop()
            _state.update { CastLogic.castFailed(it) }
        }
    }

    /**
     * 停止投屏并复位投屏状态：取消设备发现与在途投屏任务（清空引用，避免旧发现任务
     * 在退出后继续写入设备列表），清空已投出/投屏中状态及面板、设备列表、发现中与提示等
     * 瞬态 UI 状态，停掉中转代理，通知电视停止并释放协议栈进入空闲；保留用户选过的模式
     * 与当前媒体以便再次投屏。退出应用时由 `MainActivity` 在 `isFinishing` 下调用，
     * 统一完成中转代理停止、通知并停止 DLNA 控制点与投屏状态复位；停止协程运行在进程级
     * [scope] 上，不随 Activity 父作用域取消而中断。
     */
    fun stop() {
        discoverJob?.cancel()
        discoverJob = null
        castJob?.cancel()
        castJob = null
        _state.update { CastLogic.stop(it) }
        relayProxy.stop()
        val previousStop = stopJob
        val stopping = scope.launch {
            previousStop?.join()
            try {
                castApi.stop()
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: Exception) {
                // 停止投屏失败不影响本地状态：电视可能已离线
            }
        }
        stopJob = stopping
        // 停止投屏后释放协议栈资源进入空闲
        idleProtocolStack(after = stopping)
    }

    /** 取消并等待尚未结束的空闲释放，保证它不会晚于接下来的 ensureEnabled 执行。 */
    private suspend fun cancelPendingIdle() {
        val pending = idleJob ?: return
        idleJob = null
        pending.cancelAndJoin()
    }

    /**
     * 释放协议栈资源进入空闲；[after] 不为 null 时先等它结束（stop() 先通知电视
     * 停止再 idle）。已有空闲任务时先取消并等待它，保证同一时刻只有一个空闲任务。
     */
    private fun idleProtocolStack(after: Job? = null) {
        val previousIdle = idleJob
        idleJob = scope.launch {
            previousIdle?.cancelAndJoin()
            after?.join()
            idleSafely()
        }
    }

    /** 调用 [DlnaCastApi.idle] 并吞掉非取消失败：空闲释放失败不影响本地状态。 */
    private suspend fun idleSafely() {
        try {
            castApi.idle()
        } catch (cause: CancellationException) {
            throw cause
        } catch (cause: Exception) {
            // 空闲释放失败不影响本地状态
        }
    }

    private companion object {
        /** 设备发现等待时长：局域网 SSDP 通常 1-2 秒就有回应，给足 5 秒余量。 */
        const val DISCOVERY_TIMEOUT_MILLIS = 5_000L
    }
}
