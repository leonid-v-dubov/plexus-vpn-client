package ing.plexus.vpn

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import java.io.File

class FakeSharedPreferences : SharedPreferences {
    private val values = mutableMapOf<String, Any?>()

    override fun getAll(): MutableMap<String, *> = synchronized(values) { values.toMutableMap() }
    override fun getString(key: String?, defValue: String?): String? = synchronized(values) { values[key] as? String ?: defValue }
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        synchronized(values) {
            @Suppress("UNCHECKED_CAST")
            (values[key] as? Set<String>)?.toMutableSet() ?: defValues
        }
    override fun getInt(key: String?, defValue: Int): Int = synchronized(values) { values[key] as? Int ?: defValue }
    override fun getLong(key: String?, defValue: Long): Long = synchronized(values) { values[key] as? Long ?: defValue }
    override fun getFloat(key: String?, defValue: Float): Float = synchronized(values) { values[key] as? Float ?: defValue }
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = synchronized(values) { values[key] as? Boolean ?: defValue }
    override fun contains(key: String?): Boolean = synchronized(values) { values.containsKey(key) }
    override fun edit(): SharedPreferences.Editor = Editor()
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

    inner class Editor : SharedPreferences.Editor {
        private val writes = mutableMapOf<String, Any?>()
        private val removals = mutableSetOf<String>()
        private var clear = false

        override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply { writes[key.orEmpty()] = value }
        override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply { writes[key.orEmpty()] = values?.toSet() }
        override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply { writes[key.orEmpty()] = value }
        override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply { writes[key.orEmpty()] = value }
        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply { writes[key.orEmpty()] = value }
        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply { writes[key.orEmpty()] = value }
        override fun remove(key: String?): SharedPreferences.Editor = apply { removals += key.orEmpty() }
        override fun clear(): SharedPreferences.Editor = apply { clear = true }
        override fun commit(): Boolean {
            synchronized(values) {
                if (clear) values.clear()
                removals.forEach(values::remove)
                writes.forEach { (key, value) ->
                    if (value == null) values.remove(key) else values[key] = value
                }
            }
            return true
        }
        override fun apply() {
            commit()
        }
    }
}

class FakeAndroidContext(
    private val privateFilesDir: File,
    private val externalFilesDir: File = File(privateFilesDir, "external"),
) : ContextWrapper(null) {
    private val preferencesByName = mutableMapOf<String, FakeSharedPreferences>()

    override fun getApplicationContext(): Context = this

    override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
        synchronized(preferencesByName) {
            preferencesByName.getOrPut(name.orEmpty()) { FakeSharedPreferences() }
        }

    override fun getFilesDir(): File = privateFilesDir

    override fun getExternalFilesDir(type: String?): File = File(externalFilesDir, type.orEmpty())

    override fun getPackageName(): String = "ing.plexus.vpn.test"

    override fun getSystemService(name: String): Any? = null
}
