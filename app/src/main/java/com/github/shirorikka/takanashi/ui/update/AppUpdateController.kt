package com.github.shirorikka.takanashi.ui.update

import com.github.shirorikka.takanashi.data.update.AppUpdateCheck
import com.github.shirorikka.takanashi.data.update.AppUpdateCheckResult
import com.github.shirorikka.takanashi.data.update.AppUpdateChecker
import com.github.shirorikka.takanashi.data.update.AppUpdateDownloadState
import com.github.shirorikka.takanashi.data.update.AppUpdateDownloader
import com.github.shirorikka.takanashi.data.update.AppUpdateFailureReason
import com.github.shirorikka.takanashi.data.update.AppUpdateInstaller
import com.github.shirorikka.takanashi.data.update.AppUpdateStore
import com.github.shirorikka.takanashi.data.update.DownloadEvent
import com.github.shirorikka.takanashi.data.update.DownloadPlanner
import com.github.shirorikka.takanashi.data.update.DownloadRequest
import com.github.shirorikka.takanashi.data.update.DownloadStatePolicy
import com.github.shirorikka.takanashi.data.update.InstallStartResult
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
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

/** 更新弹窗内容。 */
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
    val download: AppUpdateDownloadState = AppUpdateDownloadState.Idle,
)

/**
 * 应用更新控制器：持有自动检查开关、**跳过版本** 与更新提示状态。
 *
 * 生产接线在 `TakanashiApplication` 中构造为进程级单例，由 `MainActivity` 触发
 * 冷启动自动检查。
 */
class AppUpdateController(
    private val checker: AppUpdateCheck,
    private val store: AppUpdateStore,
    private val currentVersionCode: () -> Long,
    private val currentVersionName: () -> String,
    private val isOnboardingInProgress: () -> Boolean = { false },
    private val autoCheckGate: AutoCheckGate = AutoCheckGate.processDefault,
    private val downloader: AppUpdateDownloader = AppUpdateDownloader.NoOp,
    private val installer: AppUpdateInstaller = AppUpdateInstaller.NoOp,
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
    private val persistMutex = Mutex()
    private var started = false
    private var loaded = false
    private var autoCheckTouched = false
    private var skippedTouched = false
    private var downloadTouched = false

    fun start() {
        if (started) return
        started = true
        scope.launch {
            ensureLoaded()
            reconcileBackgroundDownload()
        }
        scope.launch {
            // 后台任务观察流异常（如 WorkManager 未初始化）不应拖垮控制器
            try {
                downloader.events.collect { event -> onDownloadEvent(event) }
            } catch (cause: CancellationException) {
                throw cause
            } catch (_: Exception) {
                // 忽略：下载事件流不可用时仅失去实时进度
            }
        }
    }

    /**
     * 冷启动对账：
     * - 已完成下载对应的版本不高于当前应用版本（已安装）时清理过期记录；
     * - 没有对应后台任务的进行中状态视为已中断，转为失败可重试。
     */
    private suspend fun reconcileBackgroundDownload() {
        val current = _state.value.download
        if (current is AppUpdateDownloadState.Completed) {
            val alreadyInstalled = !ReleaseVersionPolicy.isRemoteNewer(
                localVersion = currentVersionName(),
                remoteVersion = current.versionName,
            )
            if (alreadyInstalled) {
                downloadTouched = true
                saveDownloadStateQuietly(AppUpdateDownloadState.Idle)
                _state.update { it.copy(download = AppUpdateDownloadState.Idle) }
            }
            return
        }
        if (current !is AppUpdateDownloadState.Downloading) return
        val hasWork = try {
            downloader.hasPendingWork()
        } catch (cause: CancellationException) {
            throw cause
        } catch (_: Exception) {
            false
        }
        if (hasWork) return
        val interrupted = DownloadStatePolicy.failed(current.versionName, MESSAGE_DOWNLOAD_INTERRUPTED)
        downloadTouched = true
        saveDownloadStateQuietly(interrupted)
        _state.update { it.copy(download = interrupted) }
    }

    private suspend fun onDownloadEvent(event: DownloadEvent) {
        ensureLoaded()
        val current = _state.value.download
        val updated = DownloadStatePolicy.applyEvent(current, event)
        if (updated == current) return
        downloadTouched = true
        // 先落盘再更新状态：清除全部本地数据前的等待方看到状态离开「下载中」时，
        // 取消 / 失败收尾已先写入 takanashi_update，不会被晚到的写入覆盖刚清空的 prefs。
        saveDownloadStateQuietly(updated)
        _state.update { it.copy(download = updated) }
    }

    private suspend fun saveDownloadStateQuietly(state: AppUpdateDownloadState) {
        persistMutex.withLock {
            try {
                store.saveDownloadState(state)
            } catch (cause: CancellationException) {
                throw cause
            } catch (_: Exception) {
                // 持久化失败不撤销本次会话已生效的状态
            }
        }
    }

    private fun persistDownloadState(state: AppUpdateDownloadState) {
        scope.launch { saveDownloadStateQuietly(state) }
    }

    /**
     * 取消在途下载并等待取消收尾落盘（「清除全部本地数据」清空 `takanashi_update` 前调用）：
     * 先让注入的下载器取消唯一任务并等待取消完成，再等控制器消费完取消事件——
     * 状态离开 [AppUpdateDownloadState.Downloading] 时，取消状态已先写入存储，
     * 不会再晚于清除写回刚清空的 prefs。无在途下载时幂等。
     */
    suspend fun cancelAndAwaitSettled() {
        downloader.cancelAndAwait()
        val settled = withTimeoutOrNull(CANCEL_SETTLE_TIMEOUT_MILLIS) {
            state.first { it.loaded && it.download !is AppUpdateDownloadState.Downloading }
        }
        if (settled == null) throw IllegalStateException("更新下载取消收尾超时")
        // 等所有已发起的下载状态写入落盘：确保清除 takanashi_update 时没有在途写入会晚到
        persistMutex.withLock { }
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
        persistSkippedVersion(normalized)
        _state.update { it.copy(skippedVersion = normalized, prompt = null) }
    }

    /** 开始下载新版本：清除 **跳过版本** 记录。 */
    private fun onDownloadStarted() {
        persistSkippedVersion(null)
        _state.update { it.copy(skippedVersion = null) }
    }

    /** 更新内存中的 **跳过版本** 标记并异步持久化；持久化失败不撤销本次会话已生效的选择。 */
    private fun persistSkippedVersion(value: String?) {
        skippedTouched = true
        scope.launch {
            try {
                store.saveSkippedVersion(value)
            } catch (cause: CancellationException) {
                throw cause
            } catch (_: Exception) {
                // 持久化失败不撤销本次会话已生效的选择
            }
        }
    }

    /** 开始（或重试）下载当前弹窗中的新版本：清除 **跳过版本** 记录并入队后台任务。 */
    fun startDownload() {
        val prompt = _state.value.prompt ?: return
        val asset = prompt.asset ?: return
        val plan = DownloadPlanner.plan(asset, prompt.expectedSha256) ?: return
        onDownloadStarted()
        val version = prompt.release.versionName.trim()
        val downloading = DownloadStatePolicy.started(version, plan.fileName, plan.expectedBytes)
        downloadTouched = true
        _state.update { it.copy(download = downloading) }
        persistDownloadState(downloading)
        downloader.enqueue(
            DownloadRequest(
                versionName = version,
                candidateUrls = plan.candidateUrls,
                expectedSha256 = plan.expectedSha256,
                fileName = plan.fileName,
                expectedBytes = plan.expectedBytes,
            ),
        )
    }

    /** 重试失败的下载。 */
    fun retryDownload() {
        val current = _state.value.download
        if (current is AppUpdateDownloadState.Downloading || current is AppUpdateDownloadState.Completed) return
        startDownload()
    }

    /** 取消正在进行的下载：取消后台任务并转为已取消状态（可重新下载）。 */
    fun cancelDownload() {
        val current = _state.value.download as? AppUpdateDownloadState.Downloading ?: return
        downloader.cancel()
        val cancelled = DownloadStatePolicy.cancelled(current.versionName)
        downloadTouched = true
        _state.update { it.copy(download = cancelled) }
        persistDownloadState(cancelled)
    }

    /**
     * 安装已下载完成的安装包：按权限与文件存在性决定拉起系统安装器或跳转
     * 「安装未知来源应用」设置页。已完成状态保留（用户取消系统安装器后仍可再次安装，
     * 升级到新版本后由冷启动对账清理）；文件丢失或无法拉起时转为失败提示重新下载。
     */
    fun installDownloaded() {
        val completed = _state.value.download as? AppUpdateDownloadState.Completed ?: return
        val failureMessage = when (installer.startInstall(completed.filePath, completed.versionName)) {
            InstallStartResult.StartedInstaller,
            InstallStartResult.OpenedUnknownSourcesSettings,
            -> null
            InstallStartResult.MissingFile -> MESSAGE_DOWNLOAD_FILE_MISSING
            InstallStartResult.LaunchFailed -> MESSAGE_INSTALL_LAUNCH_FAILED
        }
        if (failureMessage != null) {
            val failed = DownloadStatePolicy.failed(completed.versionName, failureMessage)
            downloadTouched = true
            _state.update { it.copy(download = failed) }
            persistDownloadState(failed)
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
            val download = try {
                store.loadDownloadState()
            } catch (cause: CancellationException) {
                throw cause
            } catch (_: Exception) {
                AppUpdateDownloadState.Idle
            }
            _state.update { current ->
                current.copy(
                    loaded = true,
                    autoCheckEnabled = if (autoCheckTouched) current.autoCheckEnabled else autoCheck,
                    skippedVersion = if (skippedTouched) current.skippedVersion else skipped,
                    download = if (downloadTouched) current.download else download,
                )
            }
            loaded = true
        }
    }

    companion object {
        /** 冷启动后自动检查的默认延迟。 */
        const val AUTO_CHECK_DELAY_MILLIS = 2_000L

        const val MESSAGE_DOWNLOAD_INTERRUPTED = "下载已中断，请重试"
        const val MESSAGE_DOWNLOAD_FILE_MISSING = "安装包文件已丢失，请重新下载"
        const val MESSAGE_INSTALL_LAUNCH_FAILED = "无法拉起系统安装器"

        /** 取消下载后等待控制器收尾落盘的上限；超时按清除失败处理，不冷重启。 */
        const val CANCEL_SETTLE_TIMEOUT_MILLIS = 10_000L
    }
}
