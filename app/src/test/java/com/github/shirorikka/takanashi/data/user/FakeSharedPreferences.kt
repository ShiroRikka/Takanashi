package com.github.shirorikka.takanashi.data.user

import android.content.SharedPreferences

/**
 * JVM 单测用的 SharedPreferences 内存替身：不依赖 Android 运行时，
 * 记录读写发生的线程，供验证持久化操作是否切到 I/O 线程。
 */
class FakeSharedPreferences(
    initial: Map<String, Any?> = emptyMap(),
    /** commit() 的返回值；置为 false 模拟写入失败（不应用本次变更）。 */
    var commitResult: Boolean = true,
) : SharedPreferences {

    private val values = LinkedHashMap<String, Any?>(initial)

    /** 每次 get/读取发生时所在线程名。 */
    val readThreads = mutableListOf<String>()

    /** 每次 commit/apply 发生时所在线程名。 */
    val commitThreads = mutableListOf<String>()

    @Synchronized
    override fun getAll(): Map<String, *> = HashMap(values)

    @Synchronized
    override fun getString(key: String, defValue: String?): String? {
        readThreads += Thread.currentThread().name
        return values[key] as? String ?: defValue
    }

    @Synchronized
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? {
        readThreads += Thread.currentThread().name
        @Suppress("UNCHECKED_CAST")
        return (values[key] as? Set<String>)?.toMutableSet() ?: defValues
    }

    @Synchronized
    override fun getInt(key: String, defValue: Int): Int {
        readThreads += Thread.currentThread().name
        return values[key] as? Int ?: defValue
    }

    @Synchronized
    override fun getLong(key: String, defValue: Long): Long {
        readThreads += Thread.currentThread().name
        return values[key] as? Long ?: defValue
    }

    @Synchronized
    override fun getFloat(key: String, defValue: Float): Float {
        readThreads += Thread.currentThread().name
        return values[key] as? Float ?: defValue
    }

    @Synchronized
    override fun getBoolean(key: String, defValue: Boolean): Boolean {
        readThreads += Thread.currentThread().name
        return values[key] as? Boolean ?: defValue
    }

    @Synchronized
    override fun contains(key: String): Boolean = values.containsKey(key)

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val pending = LinkedHashMap<String, Any?>()
        private var clearAll = false

        override fun putString(key: String, value: String?): SharedPreferences.Editor =
            apply { pending[key] = value }

        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor =
            apply { pending[key] = values?.toSet() }

        override fun putInt(key: String, value: Int): SharedPreferences.Editor =
            apply { pending[key] = value }

        override fun putLong(key: String, value: Long): SharedPreferences.Editor =
            apply { pending[key] = value }

        override fun putFloat(key: String, value: Float): SharedPreferences.Editor =
            apply { pending[key] = value }

        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor =
            apply { pending[key] = value }

        override fun remove(key: String): SharedPreferences.Editor =
            apply { pending[key] = REMOVED }

        override fun clear(): SharedPreferences.Editor = apply { clearAll = true }

        override fun commit(): Boolean = synchronized(this@FakeSharedPreferences) {
            commitThreads += Thread.currentThread().name
            if (commitResult) {
                if (clearAll) values.clear()
                pending.forEach { (key, value) ->
                    if (value === REMOVED) values.remove(key) else values[key] = value
                }
            }
            commitResult
        }

        override fun apply() {
            commit()
        }
    }

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    private companion object {
        val REMOVED = Any()
    }
}
