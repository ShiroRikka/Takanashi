package com.github.shirorikka.takanashi.ui.settings

import android.content.SharedPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 「清除全部本地数据」的执行步骤（失败归并时标明哪一步失败）。 */
enum class LocalDataResetStep {
    StopCast,
    CancelUpdateDownload,
    ClearPreferences,
    ClearUpdateFiles,
}

/** 清除全部本地数据的结果：全部成功，或带失败步骤集合的失败（失败时不冷重启，可幂等重试）。 */
sealed interface LocalDataResetResult {
    data object Cleared : LocalDataResetResult
    data class Failed(val failedSteps: Set<LocalDataResetStep>) : LocalDataResetResult
}

/**
 * 「清除全部本地数据」的执行逻辑（规格 `docs/specs/local-data-reset.md` §2）。
 *
 * 注入三份 SharedPreferences（`takanashi_user` / `takanashi_rules` / `takanashi_update`）、
 * 停止投屏的接缝、取消更新下载并等待收尾的接缝与清理 `cacheDir/app_update/` 的接缝；
 * **不注入 ImageCacheCleaner**（图片缓存不在清除范围）。
 *
 * 按固定顺序 best-effort 执行四步，任一步失败仍继续后续步骤以尽量收敛，最后汇总失败步骤；
 * 操作幂等，可重复调用重试；全部成功才返回 [LocalDataResetResult.Cleared]。
 */
class LocalDataResetter(
    private val userPrefs: SharedPreferences,
    private val rulePrefs: SharedPreferences,
    private val updatePrefs: SharedPreferences,
    private val stopCast: () -> Unit,
    private val cancelUpdateDownload: suspend () -> Unit,
    private val clearUpdateFiles: suspend () -> Unit,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    suspend fun clearAll(): LocalDataResetResult = withContext(ioDispatcher) {
        val failed = mutableSetOf<LocalDataResetStep>()

        // 1. 停止进程级投屏（无投屏时幂等）
        runStep(failed, LocalDataResetStep.StopCast) { stopCast() }

        // 2. 取消更新下载唯一任务并等待取消收尾（避免收尾写回刚清空的 takanashi_update）
        runStep(failed, LocalDataResetStep.CancelUpdateDownload) { cancelUpdateDownload() }

        // 3. commit 清空三份 SharedPreferences 整文件；任一份 commit 返回 false 视为失败
        // （需保留 commit() 的布尔结果，不能用返回 Unit 的 KTX edit(commit = true) 丢失失败检测）
        var prefsFailed = false
        listOf(userPrefs, rulePrefs, updatePrefs).forEach { prefs ->
            val cleared = try {
                prefs.edit().clear().commit()
            } catch (cause: CancellationException) {
                throw cause
            } catch (_: Exception) {
                false
            }
            if (!cleared) prefsFailed = true
        }
        if (prefsFailed) failed += LocalDataResetStep.ClearPreferences

        // 4. 递归删除 cacheDir/app_update/（含 .part 与已下载 APK，不重建空目录）
        runStep(failed, LocalDataResetStep.ClearUpdateFiles) { clearUpdateFiles() }

        if (failed.isEmpty()) LocalDataResetResult.Cleared else LocalDataResetResult.Failed(failed)
    }

    private suspend fun runStep(
        failed: MutableSet<LocalDataResetStep>,
        step: LocalDataResetStep,
        block: suspend () -> Unit,
    ) {
        try {
            block()
        } catch (cause: CancellationException) {
            throw cause
        } catch (_: Exception) {
            failed += step
        }
    }
}
