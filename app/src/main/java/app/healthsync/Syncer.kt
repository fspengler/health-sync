package app.healthsync

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

object Syncer {
    /** First sync looks back 30 days; later syncs re-send the last 3 days to catch edits. */
    suspend fun run(context: Context): String {
        val prefs = Prefs(context)
        if (!prefs.isConfigured) return "Add your Supabase URL and key first"
        val client = HealthData.client(context)
        val granted = client.permissionController.getGrantedPermissions()
        if (HealthData.READ_EXERCISE !in granted) return "Health Connect access not granted"

        val lookbackDays = if (prefs.lastSyncMillis == 0L) 30L else 3L
        val now = Instant.now()
        val from = now.minus(lookbackDays, ChronoUnit.DAYS)
        val fromDay = LocalDate.now(ZoneId.systemDefault()).minusDays(lookbackDays)

        val workouts = HealthData.readWorkouts(client, granted, from, now)
        val days = HealthData.readDays(client, granted, fromDay)
        val result = withContext(Dispatchers.IO) { Supabase.sync(prefs, workouts, days) }

        prefs.lastSyncMillis = System.currentTimeMillis()
        val status = "Synced ${result.optInt("workouts")} workouts and ${result.optInt("days")} days at " +
            java.text.DateFormat.getDateTimeInstance().format(java.util.Date())
        prefs.lastStatus = status
        return status
    }
}
