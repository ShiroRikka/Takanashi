package com.github.shirorikka.takanashi.data.user

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [UserDataStore] 的行为契约：所有实现（持久化与内存）都必须满足。
 * 子类提供空白存储上的实例，以及在同一底层存储上重新打开的新实例（模拟应用重启）。
 */
abstract class UserDataStoreContractTest {

    /** 在一个空的底层存储上创建存储实例。 */
    protected abstract fun openFreshStore(): UserDataStore

    /** 在同一底层存储上重新创建存储实例（模拟重启后重新读取）。 */
    protected open fun reopenStore(store: UserDataStore): UserDataStore = store

    @Test
    fun emptyStoreReadsDefaults() = runTest {
        val store = openFreshStore()

        assertEquals(UserData(), store.read())
        assertEquals(ThemeMode.System, store.read().themeMode)
    }

    @Test
    fun updateReturnsWrittenSnapshotAndPersists() = runTest {
        val store = openFreshStore()

        val updated = store.update { it.copy(themeMode = ThemeMode.Dark) }

        assertEquals(ThemeMode.Dark, updated.themeMode)
        assertEquals(ThemeMode.Dark, store.read().themeMode)
        assertEquals(ThemeMode.Dark, reopenStore(store).read().themeMode)
    }

    @Test
    fun updateReceivesLatestStoredStateSoEarlierChangesAreKept() = runTest {
        val store = openFreshStore()
        store.update { it.copy(themeMode = ThemeMode.Light) }

        val updated = store.update { it.copy(themeMode = ThemeMode.Dark) }

        assertEquals(UserData(themeMode = ThemeMode.Dark), updated)
        assertEquals(ThemeMode.Dark, reopenStore(store).read().themeMode)
    }

    @Test
    fun snapshotsCarryCurrentUserDataVersion() = runTest {
        val store = openFreshStore()

        assertEquals(CURRENT_USER_DATA_VERSION, store.read().userDataVersion)
        val updated = store.update { it.copy(themeMode = ThemeMode.Dark) }

        assertEquals(CURRENT_USER_DATA_VERSION, updated.userDataVersion)
        assertEquals(CURRENT_USER_DATA_VERSION, reopenStore(store).read().userDataVersion)
    }
}
