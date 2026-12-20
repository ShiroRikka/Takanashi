package com.github.shirorikka.takanashi.ui.update

import com.github.shirorikka.takanashi.data.update.AppUpdateCheck
import com.github.shirorikka.takanashi.data.update.AppUpdateCheckResult
import com.github.shirorikka.takanashi.data.update.AppUpdateChecker
import com.github.shirorikka.takanashi.data.update.AppUpdateFailureReason
import com.github.shirorikka.takanashi.data.update.AppUpdateStore
import com.github.shirorikka.takanashi.data.update.ReleaseAsset
import com.github.shirorikka.takanashi.data.update.ReleaseInfo
import com.github.shirorikka.takanashi.data.update.ReleaseVersionPolicy
import com.github.shirorikka.takanashi.data.update.SkippedVersionPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 自动检查的每进程一次性闸门：只有第一次 [tryAcquire] 成功，
 * 保证同一进程内自动检查最多执行一次。
 *
 * 生产接线（`MainActivity`）应传入进程级共享实例 [processDefault]，
 * 使同一进程内重复构造控制器时也最多自动检查一次；测试应注入独立实例避免跨测试污染。
 */
class AutoCheckGate {
    private val consumed = AtomicBoolean(false)

    fun tryAcquire(): Boolean = consumed.compareAndSet(false, true)

    companion object {
        /** 进程级共享闸门，供生产接线传入。 */
        val processDefault: AutoCheckGate = AutoCheckGate()
    }
}

/** 更新弹窗对当前新版本可执行的动作。 */
enum class AppUpdatePromptAvailability {
    /** 有 APK 资产且拿到直连 digest，可进入下载。 */
    Downloadable,

    /** 新版本没有可安装的 APK 资产。 */
    NoApkAsset,

    /** 直连 API 未返回合法 digest，无法校验，不提供下载。 */
    MissingDigest,
}

/** 更新弹窗内容（#109 渲染用）。 */
data class AppUpdatePrompt(
    val release: ReleaseInfo,
    val asset: ReleaseAsset? = null,
    val expectedSha256: String? = null,
    val availability: AppUpdatePromptAvailability = AppUpdatePromptAvailability.NoApkAsset,
    val currentVersionCode: Long = 0L,
    val currentVersionName: String = "",
) {
    val canDownload: Boolean
        get() = availability == AppUpdatePromptAvailability.Downloadable &&
            asset != null &&
            !expectedSha256.isNullOrBlank()

    val message: String
        get() = when (availability) {
            AppUpdatePromptAvailability.Downloadable -> "发现新版本 v${release.versionName}"
            AppUpdatePromptAvailability.NoApkAsset -> AppUpdateChecker.MESSAGE_NO_APK
            AppUpdatePromptAvailability.MissingDigest -> AppUpdateChecker.MESSAGE_UNVERIFIABLE
        }
}

/** 应用更新偏好与检查状态。 */
data class AppUpdateUiState(
    val loaded: Boolean = false,
    val autoCheckEnabled: Boolean = true,
    val skippedVersion: String? = null,
    val currentVersionCode: Long = 0L,
    val currentVersionName: String = "",
    val checking: Boolean = false,
    val feedback: AppUpdateCheckResult? = null,
    val prompt: AppUpdatePrompt? = null,
)

/**
 * 应用更新控制器：持有自动检查开关、**跳过版本** 与更新提示状态。
 *
 * 生产接线由 `MainActivity` 构造并触发冷启动自动检查；UI 在 #109 接入。
 */
class AppUpdateController(
    private val checker: AppUpdateCheck,
    private val store: AppUpdateStore,
    private val currentVersionCode: () -> Long,
    private val currentVersionName: () -> String,
    private val isOnboardingInProgress: () -> Boolean = { false },
    private val autoCheckGate: AutoCheckGate = AutoCheckGate.processDefault,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private val _state = MutableStateFlow(
        AppUpdateUiState(
            currentVersionCode = currentVersionCode(),
            currentVersionName = currentVersionName(),
        ),
    )
    val state: StateFlow<AppUpdateUiState> = _state.asStateFlow()

    private val loadMutex = Mutex()
    private var started = false
    private var loaded = false
    private var autoCheckTouched = false
    private var skippedTouched = false

    fun start() {
        if (started) return
        started = true
        scope.launch { ensureLoaded() }
    }

    /** 切换「自动检查更新」并持久化。 */
    fun setAutoCheckEnabled(enabled: Boolean) {
        autoCheckTouched = true
        _state.update { it.copy(autoCheckEnabled = enabled) }
        scope.launch {
            try {
                store.saveAutoCheckEnabled(enabled)
            } catch (cause: CancellationException) {
                throw cause
            } catch (_: Exception) {
                // 持久化失败不撤销本次会话已生效的选择
            }
        }
    }

    /** 关闭更新弹窗（不改变 **跳过版本** 记录）。 */
    fun dismissPrompt() {
        _state.update { it.copy(prompt = null) }
    }

    /** 手动检查更新：始终反馈结果，且不受 **跳过版本** 约束。 */
    fun checkManually() {
        scope.launch { performManualCheck() }
    }

    /**
     * 自动检查更新：每进程最多一次，受自动检查开关控制，首启引导进行中不执行，失败静默；
     * 只在发现可升级的新版本（且未被 **跳过版本** 抑制）时设置弹窗。
     */
    fun checkAutomatically() {
        scope.launch { performAutoCheck() }
    }

    /**
     * 冷启动后延迟约 [AUTO_CHECK_DELAY_MILLIS] 再触发自动检查；等价于延迟调用 [checkAutomatically]。
     * 首启引导进行中、开关关闭或本进程已检查过时静默跳过。
     */
    fun onColdStart(delayMillis: Long = AUTO_CHECK_DELAY_MILLIS) {
        scope.launch {
            if (delayMillis > 0L) delay(delayMillis)
            performAutoCheck()
        }
    }

    /** 跳过当前弹窗中的版本：记住该版本并关闭弹窗，自动检查不再提示同一版本。 */
    fun skipPromptedVersion() {
        val version = _state.value.prompt?.release?.versionName?.trim().orEmpty()
        if (version.isEmpty()) return
        val normalized = ReleaseVersionPolicy.normalizeVersion(version).takeIf(String::isNotEmpty) ?: return
        skippedTouched = true
        _state.update { it.copy(skippedVersion = normalized, prompt = null) }
        scope.launch {
            try {
                store.saveSkippedVersion(normalized)
            } catch (cause: CancellationException) {
                throw cause
            } catch (_: Exception) {
                // 持久化失败不撤销本次会话已生效的选择
            }
        }
    }

    /** 开始下载新版本：清除 **跳过版本** 记录。 */
    fun onDownloadStarted() {
        skippedTouched = true
        _state.update { it.copy(skippedVersion = null) }
        scope.launch {
            try {
                store.saveSkippedVersion(null)
            } catch (cause: CancellationException) {
                throw cause
            } catch (_: Exception) {
                // 持久化失败不撤销本次会话已生效的选择
            }
        }
    }

    private suspend fun performAutoCheck() {
        ensureLoaded()
        if (isOnboardingInProgress()) return
        if (!_state.value.autoCheckEnabled) return
        if (!autoCheckGate.tryAcquire()) return
        val result = runCheck()
        val available = result as? AppUpdateCheckResult.UpdateAvailable ?: return
        val skipped = _state.value.skippedVersion
        if (SkippedVersionPolicy.shouldSuppressAutoPrompt(skipped, available.release.versionName)) return
        _state.update { current ->
            current.copy(prompt = promptFor(available, current) ?: current.prompt)
        }
    }

    private suspend fun performManualCheck() {
        ensureLoaded()
        _state.update { it.copy(checking = true, feedback = null) }
        val result = try {
            runCheck()
        } catch (cause: CancellationException) {
            _state.update { it.copy(checking = false) }
            throw cause
        }
        _state.update { current ->
            current.copy(
                checking = false,
                feedback = result,
                // 已是最新时关闭过期弹窗；失败时保留已有弹窗（避免一次网络抖动关掉可下载的新版本）
                prompt = promptFor(result, current) ?: if (result is AppUpdateCheckResult.UpToDate) null else current.prompt,
            )
        }
    }

    private suspend fun runCheck(): AppUpdateCheckResult {
        val code = currentVersionCode()
        val name = currentVersionName()
        return try {
            checker.check(code, name)
        } catch (cause: CancellationException) {
            throw cause
        } catch (cause: Exception) {
            AppUpdateCheckResult.Failure(AppUpdateFailureReason.Network, cause = cause)
        }
    }

    private fun promptFor(
        result: AppUpdateCheckResult,
        current: AppUpdateUiState,
    ): AppUpdatePrompt? = when (result) {
        is AppUpdateCheckResult.UpdateAvailable -> AppUpdatePrompt(
            release = result.release,
            asset = result.asset,
            expectedSha256 = result.expectedSha256,
            availability = AppUpdatePromptAvailability.Downloadable,
            currentVersionCode = current.currentVersionCode,
            currentVersionName = current.currentVersionName,
        )
        is AppUpdateCheckResult.Failure -> {
            val release = result.release
            val availability = when (result.reason) {
                AppUpdateFailureReason.NoApkAsset -> AppUpdatePromptAvailability.NoApkAsset
                AppUpdateFailureReason.MissingDigest -> AppUpdatePromptAvailability.MissingDigest
                else -> null
            }
            if (release != null && availability != null) {
                AppUpdatePrompt(
                    release = release,
                    availability = availability,
                    currentVersionCode = current.currentVersionCode,
                    currentVersionName = current.currentVersionName,
                )
            } else {
                null
            }
        }
        is AppUpdateCheckResult.UpToDate -> null
    }

    private suspend fun ensureLoaded() {
        if (loaded) return
        loadMutex.withLock {
            if (loaded) return
            val autoCheck = try {
                store.loadAutoCheckEnabled()
            } catch (cause: CancellationException) {
                throw cause
            } catch (_: Exception) {
                true
            }
            val skipped = try {
                store.loadSkippedVersion()
            } catch (cause: CancellationException) {
                throw cause
            } catch (_: Exception) {
                null
            }
            _state.update { current ->
                current.copy(
                    loaded = true,
                    autoCheckEnabled = if (autoCheckTouched) current.autoCheckEnabled else autoCheck,
                    skippedVersion = if (skippedTouched) current.skippedVersion else skipped,
                )
            }
            loaded = true
        }
    }

    companion object {
        /** 冷启动后自动检查的默认延迟。 */
        const val AUTO_CHECK_DELAY_MILLIS = 2_000L
    }
}
