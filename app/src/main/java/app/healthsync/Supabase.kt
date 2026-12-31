package app.healthsync

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Calls the database functions the app is allowed to use. Each one checks the device token. */
object Supabase {
    fun sync(prefs: Prefs, workouts: JSONArray, days: JSONArray): JSONObject =
        call(prefs, "sync_health", JSONObject().put("p_workouts", workouts).put("p_days", days))

    fun syncRecords(prefs: Prefs, records: JSONArray, series: JSONArray): JSONObject =
        call(prefs, "sync_health_records", JSONObject().put("p_records", records).put("p_series", series))

    /** Today's target, totals, logged foods and pending queue entries for [day] (the phone's local date). */
    fun today(prefs: Prefs, day: String): JSONObject =
        call(prefs, "health_today", JSONObject().put("p_day", day).put("p_tz", java.time.ZoneId.systemDefault().id))

    /** Per-day food, targets, exercise and steps for the last [days] days, plus weight and body fat. */
    fun dashboard(prefs: Prefs, today: String, days: Int): JSONObject =
        call(prefs, "health_dashboard", JSONObject().put("p_today", today).put("p_days", days)
            .put("p_tz", java.time.ZoneId.systemDefault().id))

    /** Saves free text for Claude to turn into food log entries later. */
    fun queueFood(prefs: Prefs, day: String, text: String, enteredAt: String, meal: String?): JSONObject =
        call(prefs, "health_queue_food", JSONObject()
            .put("p_day", day).put("p_text", text).put("p_entered_at", enteredAt)
            .put("p_meal", meal ?: JSONObject.NULL))

    private fun call(prefs: Prefs, function: String, params: JSONObject): JSONObject {
        val body = params.put("p_token", prefs.syncToken).toString()
        val conn = URL("${prefs.supabaseUrl}/rest/v1/rpc/$function").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("apikey", prefs.supabaseKey)
            // Older "anon" keys are JWTs and also go in Authorization; new publishable keys don't.
            if (prefs.supabaseKey.startsWith("eyJ")) {
                conn.setRequestProperty("Authorization", "Bearer ${prefs.supabaseKey}")
            }
            conn.outputStream.use { it.write(body.toByteArray()) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw IOException("Supabase $code: ${text.take(300)}")
            return JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }
}
