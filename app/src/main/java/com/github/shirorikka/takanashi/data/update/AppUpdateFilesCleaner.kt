package com.github.shirorikka.takanashi.data.update

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** `cacheDir/app_update/` 目录清理边界：生产实现递归删除整个目录，测试可注入替身。 */
fun interface AppUpdateFilesCleaner {
    suspend fun clear()
}

/**
 * [AppUpdateFilesCleaner] 的生产实现：递归删除 `cacheDir/app_update/`（含 `.part`
 * 与已下载的更新安装包），**不重建空目录**；目录不存在时视为已清空。
 * 删除失败抛 [IOException]，由调用方归入失败步骤。
 */
class CacheDirAppUpdateFilesCleaner(
    private val cacheDir: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AppUpdateFilesCleaner {

    override suspend fun clear() {
        withContext(ioDispatcher) {
            val directory = File(cacheDir, AppUpdateFiles.DIRECTORY_NAME)
            if (directory.exists() && !directory.deleteRecursively()) {
                throw IOException("无法删除更新安装包目录：${directory.absolutePath}")
            }
        }
    }
}
