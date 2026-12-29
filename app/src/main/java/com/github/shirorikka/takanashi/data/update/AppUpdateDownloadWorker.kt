package com.github.shirorikka.takanashi.data.update

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import com.github.shirorikka.takanashi.data.update.AppUpdateWorkData.KEY_BYTES_DOWNLOADED
import com.github.shirorikka.takanashi.data.update.AppUpdateWorkData.KEY_CANDIDATE_URLS
import com.github.shirorikka.takanashi.data.update.AppUpdateWorkData.KEY_ERROR_MESSAGE
import com.github.shirorikka.takanashi.data.update.AppUpdateWorkData.KEY_EXPECTED_BYTES
import com.github.shirorikka.takanashi.data.update.AppUpdateWorkData.KEY_EXPECTED_SHA256
import com.github.shirorikka.takanashi.data.update.AppUpdateWorkData.KEY_FILE_NAME
import com.github.shirorikka.takanashi.data.update.AppUpdateWorkData.KEY_FILE_PATH
import com.github.shirorikka.takanashi.data.update.AppUpdateWorkData.KEY_SHA256
import com.github.shirorikka.takanashi.data.update.AppUpdateWorkData.KEY_TOTAL_BYTES
import com.github.shirorikka.takanashi.data.update.AppUpdateWorkData.KEY_VERSION_NAME

/** WorkManager 输入 / 进度 / 输出 Data 的键（下载器与 worker 共用）。 */
object AppUpdateWorkData {
    const val KEY_VERSION_NAME = "version_name"
    const val KEY_CANDIDATE_URLS = "candidate_urls"
    const val KEY_EXPECTED_SHA256 = "expected_sha256"
    const val KEY_FILE_NAME = "file_name"
    const val KEY_EXPECTED_BYTES = "expected_bytes"
    const val KEY_BYTES_DOWNLOADED = "bytes_downloaded"
    const val KEY_TOTAL_BYTES = "total_bytes"
    const val KEY_FILE_PATH = "file_path"
    const val KEY_SHA256 = "sha256"
    const val KEY_ERROR_MESSAGE = "error_message"
}

/**
 * WorkManager 薄壳：唯一工作任务（[ExistingWorkPolicy.REPLACE]、仅联网约束、指数退避），
 * 把 WorkInfo 映射为 [DownloadEvent] 暴露给控制器。真实下载逻辑在 [AppUpdateDownloadWorker]。
 */
class WorkManagerAppUpdateDownloader(
    context: Context,
) : AppUpdateDownloader {

    private val appContext = context.applicationContext
    private val workManager = WorkManager.getInstance(appContext)

    override val events: Flow<DownloadEvent> =
        workManager.getWorkInfosForUniqueWorkFlow(UNIQUE_WORK_NAME).map(::toDownloadEvent)

    override fun enqueue(request: DownloadRequest) {
        val data = Data.Builder()
            .putString(KEY_VERSION_NAME, request.versionName)
            .putString(KEY_CANDIDATE_URLS, request.candidateUrls.joinToString("\n"))
            .putString(KEY_EXPECTED_SHA256, request.expectedSha256)
            .putString(KEY_FILE_NAME, request.fileName)
            .putLong(KEY_EXPECTED_BYTES, request.expectedBytes)
            .build()
        val workRequest: OneTimeWorkRequest = OneTimeWorkRequestBuilder<AppUpdateDownloadWorker>()
            .setInputData(data)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build(),
            )
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                BACKOFF_SECONDS,
                TimeUnit.SECONDS,
            )
            .addTag(TAG)
            .build()
        workManager.enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.REPLACE, workRequest)
    }

    override fun cancel() {
        workManager.cancelUniqueWork(UNIQUE_WORK_NAME)
    }

    /** 取消唯一任务并等待该唯一任务进入结束态（CANCELLED / FAILED / SUCCEEDED）。 */
    override suspend fun cancelAndAwait() {
        workManager.cancelUniqueWork(UNIQUE_WORK_NAME)
        workManager.getWorkInfosForUniqueWorkFlow(UNIQUE_WORK_NAME)
            .first { infos -> infos.all { it.state.isFinished } }
    }

    override suspend fun hasPendingWork(): Boolean = withContext(Dispatchers.IO) {
        val infos = try {
            workManager.getWorkInfosForUniqueWork(UNIQUE_WORK_NAME).get()
        } catch (cause: CancellationException) {
            throw cause
        } catch (_: Exception) {
            return@withContext false
        }
        infos.any { !it.state.isFinished }
    }

    private fun toDownloadEvent(infos: List<WorkInfo>): DownloadEvent {
        val info = infos.lastOrNull() ?: return DownloadEvent.Cancelled("")
        val progress = info.progress
        val output = info.outputData
        val version = output.getString(KEY_VERSION_NAME)?.takeIf(String::isNotEmpty)
            ?: progress.getString(KEY_VERSION_NAME).orEmpty()
        return when (info.state) {
            WorkInfo.State.RUNNING, WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> DownloadEvent.Progress(
                versionName = version,
                fileName = progress.getString(KEY_FILE_NAME).orEmpty(),
                bytesDownloaded = progress.getLong(KEY_BYTES_DOWNLOADED, 0L),
                totalBytes = progress.getLong(KEY_TOTAL_BYTES, 0L),
            )
            WorkInfo.State.SUCCEEDED -> DownloadEvent.Completed(
                versionName = version,
                filePath = output.getString(KEY_FILE_PATH).orEmpty(),
                sha256 = output.getString(KEY_SHA256).orEmpty(),
                sizeBytes = output.getLong(KEY_BYTES_DOWNLOADED, 0L),
            )
            WorkInfo.State.FAILED -> DownloadEvent.Failed(
                versionName = version,
                message = output.getString(KEY_ERROR_MESSAGE)?.takeIf(String::isNotEmpty)
                    ?: "下载失败，请重试",
            )
            WorkInfo.State.CANCELLED -> DownloadEvent.Cancelled(version)
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "app_update_download"
        const val TAG = "app_update_download"
        const val BACKOFF_SECONDS = 30L
    }
}

/** 下载专用 OkHttp 客户端（独立于采集站 JSON 客户端，带下载超时）。 */
internal object DownloadHttpClient {
    /** 连接 / 读 / 写超时统一 5s：直连连不上时 5s 内回退镜像，读断流也尽快切换候选。 */
    private const val TIMEOUT_SECONDS = 5L

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
}

/**
 * 后台下载 worker：官方直连优先候选链（失败回退镜像）、HTTP Range 断点续传
 * （`.part` 临时文件）、大小上限校验与 SHA-256 完整性校验；通过 [setProgress]、
 * 前台通知与输出 [Data] 向控制器汇报。
 *
 * 真实网络 / 通知 / 安装器交互不做自动化测试（薄壳，按真机手动验证）；
 * 其中的判定全部委托给已单测的纯函数。
 */
class AppUpdateDownloadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val versionName = inputData.getString(KEY_VERSION_NAME).orEmpty()
        val candidateUrls = inputData.getString(KEY_CANDIDATE_URLS).orEmpty()
            .split('\n')
            .map(String::trim)
            .filter(String::isNotEmpty)
        val expectedSha256 = inputData.getString(KEY_EXPECTED_SHA256).orEmpty()
        val fileName = inputData.getString(KEY_FILE_NAME).orEmpty()
        val expectedBytes = inputData.getLong(KEY_EXPECTED_BYTES, 0L)
        if (candidateUrls.isEmpty() || expectedSha256.isEmpty() || fileName.isEmpty()) {
            return failedResult(versionName, "下载参数不完整")
        }
        DownloadVerificationPolicy.checkDeclaredSize(expectedBytes)?.let { reason ->
            return failedResult(versionName, DownloadVerificationPolicy.messageFor(reason))
        }

        // 前台通知：Android 12+ 后台启动前台服务可能被拒绝，失败不阻断下载
        try {
            setForeground(AppUpdateNotifications.foregroundInfo(applicationContext, versionName, null))
        } catch (cause: CancellationException) {
            throw cause
        } catch (_: Exception) {
            // 忽略：无通知权限或前台服务受限时继续后台下载
        }

        val directory = AppUpdateFiles.directory(applicationContext.cacheDir)
        val partFile = File(directory, "$fileName${AppUpdateFiles.PART_SUFFIX}")
        val targetFile = File(directory, fileName)

        val error = downloadWithFallback(
            versionName = versionName,
            candidateUrls = candidateUrls,
            fileName = fileName,
            partFile = partFile,
            targetFile = targetFile,
            expectedSha256 = expectedSha256,
            expectedBytes = expectedBytes,
        )
        if (error != null) return failedResult(versionName, error.message)

        return Result.success(
            Data.Builder()
                .putString(KEY_VERSION_NAME, versionName)
                .putString(KEY_FILE_PATH, targetFile.absolutePath)
                .putString(KEY_SHA256, expectedSha256)
                .putLong(KEY_BYTES_DOWNLOADED, targetFile.length())
                .build(),
        )
    }

    /**
     * 下载失败信息：用户可读文案 + 是否永久失败（永久失败不再尝试后续候选地址，
     * 由校验策略的 [DownloadVerificationPolicy.Rejection] 判定，不依赖文案字符串比较）。
     */
    private data class DownloadFailure(
        val message: String,
        val permanent: Boolean = false,
    )

    /** 依次尝试候选地址；返回 null 表示下载并校验成功，否则返回最终错误。 */
    private suspend fun downloadWithFallback(
        versionName: String,
        candidateUrls: List<String>,
        fileName: String,
        partFile: File,
        targetFile: File,
        expectedSha256: String,
        expectedBytes: Long,
    ): DownloadFailure? {
        var lastError = DownloadFailure("下载失败，请重试")
        for (url in candidateUrls) {
            val error = try {
                downloadFrom(url, versionName, fileName, partFile, targetFile, expectedSha256, expectedBytes)
            } catch (cause: CancellationException) {
                throw cause
            } catch (_: Exception) {
                DownloadFailure("下载失败，请重试")
            }
            if (error == null) return null
            lastError = error
            if (error.permanent) return error
        }
        return lastError
    }

    private suspend fun downloadFrom(
        url: String,
        versionName: String,
        fileName: String,
        partFile: File,
        targetFile: File,
        expectedSha256: String,
        expectedBytes: Long,
    ): DownloadFailure? {
        val client = DownloadHttpClient.client
        val existingBytes = if (partFile.exists()) partFile.length() else 0L
        val builder = Request.Builder().url(url)
        DownloadResumePolicy.rangeHeader(existingBytes)?.let { builder.header("Range", it) }
        val response = client.newCall(builder.build()).execute()
        response.use { result ->
            val disposition = DownloadResumePolicy.decideResponse(
                statusCode = result.code,
                existingBytes = existingBytes,
                contentRangeStart = DownloadResumePolicy.parseContentRangeStart(result.header("Content-Range")),
            )
            if (disposition == DownloadResumePolicy.ResponseDisposition.FAIL) {
                return DownloadFailure("下载失败，请重试")
            }
            val total = DownloadResumePolicy.parseContentRangeTotal(result.header("Content-Range"))
                ?: result.body?.contentLength()?.takeIf { it > 0L }
            DownloadVerificationPolicy.checkTotalSize(total)?.let { reason ->
                partFile.delete()
                return failureFor(reason)
            }
            if (disposition == DownloadResumePolicy.ResponseDisposition.RESTART_FROM_ZERO) {
                partFile.delete()
            }
            val append = disposition == DownloadResumePolicy.ResponseDisposition.APPEND_FROM_EXISTING &&
                partFile.exists()
            val body = result.body ?: return DownloadFailure("下载失败，请重试")
            var written = if (append) partFile.length() else 0L
            var lastReported = -1L
            var lastPercent: Int? = null
            var oversized = false
            FileOutputStream(partFile, append).use { output ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        written += read
                        if (written > DownloadVerificationPolicy.MAX_APK_BYTES) {
                            oversized = true
                            break
                        }
                        if (written - lastReported >= PROGRESS_STEP_BYTES) {
                            lastReported = written
                            val totalForProgress = total ?: expectedBytes
                            lastPercent = reportProgress(
                                versionName, fileName, written, totalForProgress, lastPercent,
                            )
                        }
                    }
                }
            }
            if (oversized) {
                partFile.delete()
                return failureFor(DownloadVerificationPolicy.Rejection.SizeCapExceeded)
            }
            val totalForProgress = total ?: expectedBytes
            reportProgress(versionName, fileName, written, totalForProgress, lastPercent)
        }
        val sha256 = partFile.inputStream().use { UpdateDigest.sha256Hex(it) }
        val verification = DownloadVerificationPolicy.verify(
            actualSha256 = sha256,
            expectedSha256 = expectedSha256,
            actualBytes = partFile.length(),
            expectedBytes = expectedBytes,
        )
        if (verification is DownloadVerificationPolicy.Result.Rejected) {
            partFile.delete()
            return failureFor(verification.reason)
        }
        if (targetFile.exists()) targetFile.delete()
        if (!partFile.renameTo(targetFile)) {
            partFile.copyTo(targetFile, overwrite = true)
            partFile.delete()
        }
        return null
    }

    /** 汇报下载进度到 WorkInfo 与前台通知；返回本次百分比（供去重）。 */
    private suspend fun reportProgress(
        versionName: String,
        fileName: String,
        bytesDownloaded: Long,
        totalBytes: Long,
        lastPercent: Int?,
    ): Int? {
        val percent = DownloadStatePolicy.progressPercent(bytesDownloaded, totalBytes)
        setProgress(
            Data.Builder()
                .putString(KEY_VERSION_NAME, versionName)
                .putString(KEY_FILE_NAME, fileName)
                .putLong(KEY_BYTES_DOWNLOADED, bytesDownloaded)
                .putLong(KEY_TOTAL_BYTES, totalBytes)
                .build(),
        )
        if (percent != lastPercent) {
            try {
                setForeground(AppUpdateNotifications.foregroundInfo(applicationContext, versionName, percent))
            } catch (cause: CancellationException) {
                throw cause
            } catch (_: Exception) {
                // 通知更新失败不影响下载
            }
        }
        return percent
    }

    /** 按结构化拒绝原因映射失败信息；大小/完整性类拒绝为永久失败，不重试其它候选地址。 */
    private fun failureFor(reason: DownloadVerificationPolicy.Rejection): DownloadFailure {
        val permanent = when (reason) {
            DownloadVerificationPolicy.Rejection.SizeCapExceeded,
            DownloadVerificationPolicy.Rejection.Sha256Mismatch,
            DownloadVerificationPolicy.Rejection.SizeMismatch,
            -> true
            DownloadVerificationPolicy.Rejection.MissingDigest -> false
        }
        return DownloadFailure(
            message = DownloadVerificationPolicy.messageFor(reason),
            permanent = permanent,
        )
    }

    private fun failedResult(versionName: String, message: String): Result = Result.failure(
        Data.Builder()
            .putString(KEY_VERSION_NAME, versionName)
            .putString(KEY_ERROR_MESSAGE, message)
            .build(),
    )

    override suspend fun getForegroundInfo(): ForegroundInfo = AppUpdateNotifications.foregroundInfo(
        applicationContext,
        inputData.getString(KEY_VERSION_NAME).orEmpty(),
        percent = null,
    )

    private companion object {
        const val BUFFER_SIZE = 64 * 1024
        const val PROGRESS_STEP_BYTES = 512L * 1024L
    }
}
