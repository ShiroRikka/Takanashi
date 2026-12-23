package com.github.shirorikka.takanashi.data.user

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [SharedPrefsUserDataStore] 的持久化契约：满足通用 [UserDataStoreContractTest]，
 * 并把主题偏好以 JSON 存进 SharedPreferences；缺失/损坏数据宽容回退默认，不崩溃。
 */
class SharedPrefsUserDataStoreTest : UserDataStoreContractTest() {

    private var prefs = FakeSharedPreferences()

    override fun openFreshStore(): UserDataStore {
        prefs = FakeSharedPreferences()
        return SharedPrefsUserDataStore(prefs)
    }

    override fun reopenStore(store: UserDataStore): UserDataStore =
        SharedPrefsUserDataStore(prefs)

    @Test
    fun persistedValueIsJsonAndRoundTripsThroughANewStore() = runTest {
        val store = openFreshStore()

        store.update { it.copy(themeMode = ThemeMode.Dark) }

        assertEquals(
            """{"themeMode":"Dark","userDataVersion":1}""",
            prefs.getString(SharedPrefsUserDataStore.KEY_USER_DATA, null),
        )
        assertEquals(ThemeMode.Dark, reopenStore(store).read().themeMode)
    }

    @Test
    fun missingOrBlankStoredJsonFallsBackToDefaults() = runTest {
        for (raw in listOf(null, "", "   ")) {
            prefs = FakeSharedPreferences(
                if (raw == null) emptyMap() else mapOf(SharedPrefsUserDataStore.KEY_USER_DATA to raw),
            )
            val store = SharedPrefsUserDataStore(prefs)

            assertEquals(UserData(), store.read())
        }
    }

    @Test
    fun malformedJsonFallsBackToDefaultsAndNextUpdateHealsStorage() = runTest {
        prefs = FakeSharedPreferences(
            mapOf(SharedPrefsUserDataStore.KEY_USER_DATA to """{"themeMode": "Dar"""),
        )
        val store = SharedPrefsUserDataStore(prefs)

        assertEquals(UserData(), store.read())

        val updated = store.update { it.copy(themeMode = ThemeMode.Light) }

        assertEquals(ThemeMode.Light, updated.themeMode)
        assertEquals(
            """{"themeMode":"Light","userDataVersion":1}""",
            prefs.getString(SharedPrefsUserDataStore.KEY_USER_DATA, null),
        )
        assertEquals(ThemeMode.Light, reopenStore(store).read().themeMode)
    }

    @Test
    fun wrongRootShapeFallsBackToDefaults() = runTest {
        for (raw in listOf("[]", "42", "\"text\"", "null", "true")) {
            prefs = FakeSharedPreferences(mapOf(SharedPrefsUserDataStore.KEY_USER_DATA to raw))
            val store = SharedPrefsUserDataStore(prefs)

            assertEquals("raw=$raw", UserData(), store.read())
        }
    }

    @Test
    fun unknownOrNullThemeValueFallsBackToDefaultField() = runTest {
        for (raw in listOf("""{"themeMode":"Solarized"}""", """{"themeMode":null}""", """{"themeMode":7}""")) {
            prefs = FakeSharedPreferences(mapOf(SharedPrefsUserDataStore.KEY_USER_DATA to raw))
            val store = SharedPrefsUserDataStore(prefs)

            assertEquals("raw=$raw", UserData(), store.read())
        }
    }

    @Test
    fun missingFieldAndUnknownFutureFieldsAreTolerated() = runTest {
        prefs = FakeSharedPreferences(mapOf(SharedPrefsUserDataStore.KEY_USER_DATA to "{}"))
        assertEquals(ThemeMode.System, SharedPrefsUserDataStore(prefs).read().themeMode)

        // 未来版本写入的未知字段不应让当前版本读失败
        prefs = FakeSharedPreferences(
            mapOf(
                SharedPrefsUserDataStore.KEY_USER_DATA to
                    """{"themeMode":"Dark","favorites":["vod-1"],"watchHistory":[{"vodId":"1","episode":2}]}""",
            ),
        )
        assertEquals(ThemeMode.Dark, SharedPrefsUserDataStore(prefs).read().themeMode)
    }

    @Test
    fun readsAndWritesRunOffTheCallerThread() = runTest {
        val fake = FakeSharedPreferences()
        prefs = fake
        val store = SharedPrefsUserDataStore(fake)
        val callerThread = Thread.currentThread().name

        store.update { it.copy(themeMode = ThemeMode.Dark) }
        store.read()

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
}
