package app.healthsync

import android.content.Context
import java.security.SecureRandom

class Prefs(context: Context) {
    companion object {
        /** Fred's Supabase project. Only the publishable key is entered on the phone. */
        const val DEFAULT_URL = "https://cjedcwbjlyfgmiyudlpu.supabase.co"
    }

    private val sp = context.getSharedPreferences("healthsync", Context.MODE_PRIVATE)

    var supabaseUrl: String
        get() = sp.getString("url", null)?.takeIf { it.isNotBlank() } ?: DEFAULT_URL
        set(v) = sp.edit().putString("url", v.trim().trimEnd('/')).apply()

    var supabaseKey: String
        get() = sp.getString("key", "") ?: ""
        set(v) = sp.edit().putString("key", v.trim()).apply()

    var lastSyncMillis: Long
        get() = sp.getLong("last_sync", 0L)
        set(v) = sp.edit().putLong("last_sync", v).apply()

    var lastStatus: String
        get() = sp.getString("last_status", "Not synced yet") ?: ""
        set(v) = sp.edit().putString("last_status", v).apply()

    /** Full-history import progress: the epoch day still to be imported up to, or -1 when none is under way. */
    var historyEndDay: Long
        get() = sp.getLong("history_end_day", -1L)
        set(v) = sp.edit().putLong("history_end_day", v).apply()

    /** The same progress marker for one record type; [clearHistoryProgress] resets them all. */
    fun historyEndDay(type: String): Long = sp.getLong("history_end_day_$type", -1L)
    fun setHistoryEndDay(type: String, day: Long) = sp.edit().putLong("history_end_day_$type", day).apply()

    fun clearHistoryProgress() {
        val editor = sp.edit()
        sp.all.keys.filter { it.startsWith("history_end_day") }.forEach { editor.remove(it) }
        editor.apply()
    }

    /** Last answer from health_today, shown by the widget until the next refresh. */
    var widgetCache: String
        get() = sp.getString("widget_cache", "") ?: ""
        set(v) = sp.edit().putString("widget_cache", v).apply()

    var widgetUpdatedMillis: Long
        get() = sp.getLong("widget_updated", 0L)
        set(v) = sp.edit().putLong("widget_updated", v).apply()

    var widgetError: String
        get() = sp.getString("widget_error", "") ?: ""
        set(v) = sp.edit().putString("widget_error", v).apply()

    var dashboardCache: String
        get() = sp.getString("dash_cache", "") ?: ""
        set(v) = sp.edit().putString("dash_cache", v).apply()

    var dashboardDays: Int
        get() = sp.getInt("dash_days", 14)
        set(v) = sp.edit().putInt("dash_days", v).apply()

    /** Random per-install secret. The database stores only its SHA-256 hash. */
    val syncToken: String
        get() {
            sp.getString("token", null)?.let { return it }
            val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val token = bytes.joinToString("") { "%02x".format(it) }
            sp.edit().putString("token", token).apply()
            return token
        }

    val isConfigured: Boolean
        get() = supabaseUrl.startsWith("https://") && supabaseKey.isNotBlank()
}
