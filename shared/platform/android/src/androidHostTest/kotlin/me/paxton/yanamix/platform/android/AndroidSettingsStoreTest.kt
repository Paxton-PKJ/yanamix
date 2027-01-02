package me.paxton.yanamix.platform.android

import android.content.SharedPreferences
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import me.paxton.yanamix.platform.api.storage.SettingsStoreEntry

class AndroidSettingsStoreTest {

    @Test
    fun writeBatchCommitsAllEntriesInSingleSharedPreferencesCommit() = runBlocking {
        val prefs = FakeSharedPreferences()
        val store = AndroidSettingsStore(prefs)

        store.writeBatch(
            listOf(
                SettingsStoreEntry.StringEntry("selected_palette", "Green"),
                SettingsStoreEntry.BooleanEntry("dynamic_color_enabled", false),
                SettingsStoreEntry.StringEntry("temp_key", "to-remove"),
            ),
        )

        assertEquals(1, prefs.commitCalls)
        assertEquals("Green", store.readString("selected_palette"))
        assertEquals(false, store.readBoolean("dynamic_color_enabled"))
        assertEquals("to-remove", store.readString("temp_key"))

        store.writeBatch(
            listOf(
                SettingsStoreEntry.StringEntry("temp_key", null),
                SettingsStoreEntry.BooleanEntry("dynamic_color_enabled", null),
            ),
        )

        assertEquals(2, prefs.commitCalls)
        assertNull(store.readString("temp_key"))
        assertNull(store.readBoolean("dynamic_color_enabled"))
    }

    @Test
    fun writeBatchThrowsAndLeavesPreferencesUnchangedWhenCommitReturnsFalse() = runBlocking {
        val prefs = FakeSharedPreferences()
        val store = AndroidSettingsStore(prefs)
        store.writeBatch(
            listOf(
                SettingsStoreEntry.StringEntry("selected_palette", "Blue"),
                SettingsStoreEntry.BooleanEntry("dynamic_color_enabled", true),
            ),
        )

        prefs.failCommit = true
        assertFailsWith<IllegalStateException> {
            store.writeBatch(
                listOf(
                    SettingsStoreEntry.StringEntry("selected_palette", "Green"),
                    SettingsStoreEntry.BooleanEntry("dynamic_color_enabled", false),
                ),
            )
        }

        assertEquals(2, prefs.commitCalls)
        assertEquals("Blue", store.readString("selected_palette"))
        assertEquals(true, store.readBoolean("dynamic_color_enabled"))
    }

    private class FakeSharedPreferences : SharedPreferences {
        private val data = mutableMapOf<String, Any>()
        var commitCalls = 0
        var failCommit = false

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val staged = mutableListOf<(MutableMap<String, Any>) -> Unit>()

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) {
                    staged += { map -> if (value == null) map.remove(key) else map[key] = value }
                }
            }

            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = this
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = this
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = this
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = this

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) {
                    staged += { map -> map[key] = value }
                }
            }

            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) {
                    staged += { map -> map.remove(key) }
                }
            }

            override fun clear(): SharedPreferences.Editor = apply {
                staged += { map -> map.clear() }
            }

            override fun commit(): Boolean {
                commitCalls++
                if (failCommit) return false
                staged.forEach { it(data) }
                return true
            }

            override fun apply() {
                commit()
            }
        }
    }
}
