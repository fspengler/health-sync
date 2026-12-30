package app.healthsync

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Calls the one database function the app is allowed to use: public.sync_health. */
object Supabase {
    fun sync(prefs: Prefs, workouts: JSONArray, days: JSONArray): JSONObject {
        val body = JSONObject()
            .put("p_token", prefs.syncToken)
            .put("p_workouts", workouts)
            .put("p_days", days)
            .toString()
        val conn = URL("${prefs.supabaseUrl}/rest/v1/rpc/sync_health").openConnection() as HttpURLConnection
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
