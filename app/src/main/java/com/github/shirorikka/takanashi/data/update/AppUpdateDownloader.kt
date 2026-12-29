package com.github.shirorikka.takanashi.data.update

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** 启动后台下载所需的请求数据（由 [DownloadPlanner] 生成）。 */
data class DownloadRequest(
    val versionName: String,
    val candidateUrls: List<String>,
    val expectedSha256: String,
    val fileName: String,
    val expectedBytes: Long,
)

/**
 * 后台下载事件（控制器消费；生产实现由 WorkManager 的 WorkInfo 映射而来）。
 *
 * [Progress.versionName] 可能为空串（WorkManager 排队阶段尚未写入进度数据），
 * 此时由 [DownloadStatePolicy.applyEvent] 归入当前进行中的版本。
 */
sealed interface DownloadEvent {
    data class Progress(
        val versionName: String,
        val fileName: String,
        val bytesDownloaded: Long,
        val totalBytes: Long,
    ) : DownloadEvent

    data class Completed(
        val versionName: String,
        val filePath: String,
        val sha256: String,
        val sizeBytes: Long,
    ) : DownloadEvent

    data class Failed(
        val versionName: String,
        val message: String,
    ) : DownloadEvent

    data class Cancelled(
        val versionName: String,
    ) : DownloadEvent
}

/**
 * 后台下载调度接缝：控制器依赖此接口启动/取消下载并观察后台进度；
 * 生产实现为 WorkManager（`WorkManagerAppUpdateDownloader`），测试用脚本化替身。
 */
interface AppUpdateDownloader {
    /** 观察后台下载事件流（冷启动即反映当前后台任务状态）。 */
    val events: Flow<DownloadEvent>

    /** 入队（或替换）当前版本的下载任务。 */
    fun enqueue(request: DownloadRequest)

    /** 取消当前下载任务。 */
    fun cancel()

    /**
     * 取消当前下载任务并等待取消完成（「清除全部本地数据」清空 `takanashi_update` 前调用，
     * 避免任务收尾把取消 / 失败状态写回刚清空的 prefs）。默认委托 [cancel]；
     * WorkManager 实现等待唯一任务进入结束态。
     */
    suspend fun cancelAndAwait() {
        cancel()
    }

    /** 当前是否仍存在对应后台任务（含已结束但尚未清理的），用于冷启动对账。 */
    suspend fun hasPendingWork(): Boolean

    companion object {
        /** 默认替身：不调度任何后台任务（测试/未接线场景）。 */
        val NoOp: AppUpdateDownloader = object : AppUpdateDownloader {
            override val events: Flow<DownloadEvent> = emptyFlow()

            override fun enqueue(request: DownloadRequest) = Unit

            override fun cancel() = Unit

            override suspend fun hasPendingWork(): Boolean = false
        }
    }
}
