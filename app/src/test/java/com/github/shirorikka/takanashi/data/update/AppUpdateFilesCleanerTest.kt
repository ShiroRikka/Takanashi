package com.github.shirorikka.takanashi.data.update

import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * [CacheDirAppUpdateFilesCleaner] 行为测试：递归删除 `cacheDir/app_update/`（含 `.part`
 * 与已下载 APK），不重建空目录；目录不存在时幂等。
 */
class CacheDirAppUpdateFilesCleanerTest {

    @Test
    fun clearDeletesAppUpdateDirectoryWithPartsAndApksWithoutRecreatingIt() = runTest {
        val cacheDir = File(System.getProperty("java.io.tmpdir"), "takanashi-test-${System.nanoTime()}")
        val updateDir = File(cacheDir, AppUpdateFiles.DIRECTORY_NAME)
        assertTrue(updateDir.mkdirs())
        File(updateDir, "Takanashi-2.0.0.apk").writeBytes(byteArrayOf(1, 2, 3))
        File(updateDir, "Takanashi-2.0.0.apk.part").writeBytes(byteArrayOf(4, 5))
        val nested = File(updateDir, "nested")
        assertTrue(nested.mkdirs())
        File(nested, "old.apk").writeBytes(byteArrayOf(6))
        val cleaner = CacheDirAppUpdateFilesCleaner(cacheDir, UnconfinedTestDispatcher(testScheduler))

        cleaner.clear()

        assertFalse(updateDir.exists())
        assertTrue(cacheDir.exists())
        // 幂等：再次清理不报错，也不重建空目录
        cleaner.clear()
        assertFalse(updateDir.exists())

        cacheDir.deleteRecursively()
    }

    @Test
    fun clearOnMissingDirectoryIsNoOp() = runTest {
        val cacheDir = File(System.getProperty("java.io.tmpdir"), "takanashi-test-missing-${System.nanoTime()}")
        assertTrue(cacheDir.mkdirs())
        val cleaner = CacheDirAppUpdateFilesCleaner(cacheDir, UnconfinedTestDispatcher(testScheduler))

        cleaner.clear()

        assertFalse(File(cacheDir, AppUpdateFiles.DIRECTORY_NAME).exists())
        cacheDir.deleteRecursively()
    }
}
