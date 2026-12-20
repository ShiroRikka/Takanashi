package com.github.shirorikka.takanashi.data.update

import com.github.shirorikka.takanashi.data.user.FakeSharedPreferences
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateStoreTest {

    @Test
    fun missingPreferencesFallBackToDefaults() = runTest {
        val store = SharedPrefsAppUpdateStore(FakeSharedPreferences())

        assertTrue(store.loadAutoCheckEnabled())
        assertNull(store.loadSkippedVersion())
    }

    @Test
    fun sharedPrefsStorePersistsAutoCheckToggleAndSkippedVersion() = runTest {
        val prefs = FakeSharedPreferences()
        val store = SharedPrefsAppUpdateStore(prefs)

        store.saveAutoCheckEnabled(false)
        store.saveSkippedVersion("2.0.0")

        assertFalse(store.loadAutoCheckEnabled())
        assertEquals("2.0.0", store.loadSkippedVersion())
        assertFalse(prefs.getBoolean(SharedPrefsAppUpdateStore.KEY_AUTO_CHECK_ENABLED, true))
        assertEquals("2.0.0", prefs.getString(SharedPrefsAppUpdateStore.KEY_SKIPPED_VERSION, null))

        // 模拟重启：同一份 SharedPreferences 上的新 store 仍读到相同值
        val restarted = SharedPrefsAppUpdateStore(prefs)
        assertFalse(restarted.loadAutoCheckEnabled())
        assertEquals("2.0.0", restarted.loadSkippedVersion())
    }

    @Test
    fun skippedVersionIsNormalizedAndBlankClearsRecord() = runTest {
        val prefs = FakeSharedPreferences()
        val store = SharedPrefsAppUpdateStore(prefs)

        store.saveSkippedVersion("  v1.2.3  ")
        assertEquals("1.2.3", store.loadSkippedVersion())
        assertEquals("1.2.3", prefs.getString(SharedPrefsAppUpdateStore.KEY_SKIPPED_VERSION, null))

        store.saveSkippedVersion(null)
        assertNull(store.loadSkippedVersion())
        assertFalse(prefs.contains(SharedPrefsAppUpdateStore.KEY_SKIPPED_VERSION))

        store.saveSkippedVersion("   ")
        assertNull(store.loadSkippedVersion())
    }

    @Test
    fun corruptedStoredValuesFallBackTolerantly() = runTest {
        val wrongTypes = FakeSharedPreferences(
            mapOf(
                SharedPrefsAppUpdateStore.KEY_AUTO_CHECK_ENABLED to "not-a-boolean",
                SharedPrefsAppUpdateStore.KEY_SKIPPED_VERSION to 42,
            ),
        )
        val wrongTypesStore = SharedPrefsAppUpdateStore(wrongTypes)
        assertTrue(wrongTypesStore.loadAutoCheckEnabled())
        assertNull(wrongTypesStore.loadSkippedVersion())

        val blankSkipped = FakeSharedPreferences(
            mapOf(SharedPrefsAppUpdateStore.KEY_SKIPPED_VERSION to "   "),
        )
        assertNull(SharedPrefsAppUpdateStore(blankSkipped).loadSkippedVersion())
    }

    @Test
    fun readsAndWritesRunOffTheCallerThread() = runTest {
        val fake = FakeSharedPreferences()
        val store = SharedPrefsAppUpdateStore(fake)
        val callerThread = Thread.currentThread().name

        store.saveAutoCheckEnabled(false)
        store.saveSkippedVersion("2.0.0")
        store.loadAutoCheckEnabled()
        store.loadSkippedVersion()

        assertTrue(fake.readThreads.isNotEmpty())
        assertTrue(fake.commitThreads.isNotEmpty())
        assertTrue(
            "reads ran on caller thread: ${fake.readThreads}",
            fake.readThreads.none { it == callerThread },
        )
        assertTrue(
            "writes ran on caller thread: ${fake.commitThreads}",
            fake.commitThreads.none { it == callerThread },
        )
    }

    @Test
    fun inMemoryStoreWorksForTestsAndNormalizesSkippedVersion() = runTest {
        val store = InMemoryAppUpdateStore()

        assertTrue(store.loadAutoCheckEnabled())
        assertNull(store.loadSkippedVersion())

        store.saveAutoCheckEnabled(false)
        store.saveSkippedVersion(" v3.0.0 ")
        assertFalse(store.loadAutoCheckEnabled())
        assertEquals("3.0.0", store.loadSkippedVersion())

        store.saveSkippedVersion("")
        assertNull(store.loadSkippedVersion())
    }

    @Test
    fun missingDownloadStateFallsBackToIdle() = runTest {
        val store = SharedPrefsAppUpdateStore(FakeSharedPreferences())
        assertEquals(AppUpdateDownloadState.Idle, store.loadDownloadState())
    }

    @Test
    fun completedDownloadStatePersistsAcrossRestart() = runTest {
        val prefs = FakeSharedPreferences()
        val store = SharedPrefsAppUpdateStore(prefs)
        val completed = AppUpdateDownloadState.Completed(
            versionName = "2.0.0",
            filePath = "/data/cache/app_update/Takanashi-2.0.0.apk",
            sha256 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
            sizeBytes = 12_345_678L,
        )

        store.saveDownloadState(completed)

        assertEquals(completed, store.loadDownloadState())
        assertEquals(completed, SharedPrefsAppUpdateStore(prefs).loadDownloadState())
        assertEquals(
            "completed",
            prefs.getString(SharedPrefsAppUpdateStore.KEY_DOWNLOAD_STATE, null),
        )
    }

    @Test
    fun downloadingFailedAndCancelledDownloadStatesRoundTrip() = runTest {
        val prefs = FakeSharedPreferences()
        val store = SharedPrefsAppUpdateStore(prefs)

        val downloading = AppUpdateDownloadState.Downloading(
            versionName = "2.0.0",
            fileName = "Takanashi-2.0.0.apk",
            bytesDownloaded = 100L,
            totalBytes = 1000L,
        )
        store.saveDownloadState(downloading)
        assertEquals(downloading, store.loadDownloadState())

        val failed = AppUpdateDownloadState.Failed("2.0.0", "下载失败，请检查网络")
        store.saveDownloadState(failed)
        assertEquals(failed, store.loadDownloadState())

        val cancelled = AppUpdateDownloadState.Cancelled("2.0.0")
        store.saveDownloadState(cancelled)
        assertEquals(cancelled, store.loadDownloadState())

        store.saveDownloadState(AppUpdateDownloadState.Idle)
        assertEquals(AppUpdateDownloadState.Idle, store.loadDownloadState())
        assertFalse(prefs.contains(SharedPrefsAppUpdateStore.KEY_DOWNLOAD_STATE))
    }

    @Test
    fun corruptedDownloadStateFallsBackToIdle() = runTest {
        val unknownState = SharedPrefsAppUpdateStore(
            FakeSharedPreferences(
                mapOf(
                    SharedPrefsAppUpdateStore.KEY_DOWNLOAD_STATE to "bogus",
                    SharedPrefsAppUpdateStore.KEY_DOWNLOAD_VERSION to "2.0.0",
                ),
            ),
        )
        assertEquals(AppUpdateDownloadState.Idle, unknownState.loadDownloadState())

        val completedWithoutPath = SharedPrefsAppUpdateStore(
            FakeSharedPreferences(
                mapOf(
                    SharedPrefsAppUpdateStore.KEY_DOWNLOAD_STATE to "completed",
                    SharedPrefsAppUpdateStore.KEY_DOWNLOAD_VERSION to "2.0.0",
                ),
            ),
        )
        assertEquals(AppUpdateDownloadState.Idle, completedWithoutPath.loadDownloadState())

        val wrongTypes = SharedPrefsAppUpdateStore(
            FakeSharedPreferences(
                mapOf(
                    SharedPrefsAppUpdateStore.KEY_DOWNLOAD_STATE to 42,
                    SharedPrefsAppUpdateStore.KEY_DOWNLOAD_VERSION to true,
                ),
            ),
        )
        assertEquals(AppUpdateDownloadState.Idle, wrongTypes.loadDownloadState())
    }

    @Test
    fun inMemoryStorePersistsDownloadState() = runTest {
        val store = InMemoryAppUpdateStore()
        assertEquals(AppUpdateDownloadState.Idle, store.loadDownloadState())

        val completed = AppUpdateDownloadState.Completed("2.0.0", "/tmp/a.apk", "a".repeat(64), 10L)
        store.saveDownloadState(completed)
        assertEquals(completed, store.loadDownloadState())
    }
}
