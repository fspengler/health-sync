package app.healthsync

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Calls the two database functions the app is allowed to use. */
object Supabase {
    fun sync(prefs: Prefs, workouts: JSONArray, days: JSONArray): JSONObject =
        call(prefs, "sync_health", JSONObject().put("p_workouts", workouts).put("p_days", days))

    fun syncRecords(prefs: Prefs, records: JSONArray, series: JSONArray): JSONObject =
        call(prefs, "sync_health_records", JSONObject().put("p_records", records).put("p_series", series))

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
