package app.healthsync

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

object Syncer {
    /** First sync looks back 30 days; later syncs re-send everything since 3 days before the last one. */
    suspend fun run(context: Context): String {
        val prefs = Prefs(context)
        if (!prefs.isConfigured) return "Add your Supabase URL and key first"
        val client = HealthData.client(context)
        val granted = client.permissionController.getGrantedPermissions()
        if (HealthData.READ_EXERCISE !in granted) return "Health Connect access not granted"

        val lookbackDays = if (prefs.lastSyncMillis == 0L) 30L
            else (3 + ChronoUnit.DAYS.between(Instant.ofEpochMilli(prefs.lastSyncMillis), Instant.now())).coerceIn(3L, 30L)
        val now = Instant.now()
        val from = now.minus(lookbackDays, ChronoUnit.DAYS)
        val fromDay = LocalDate.now(ZoneId.systemDefault()).minusDays(lookbackDays)

        val workouts = HealthData.readWorkouts(client, granted, from, now)
        val days = HealthData.readDays(client, granted, fromDay, LocalDate.now(ZoneId.systemDefault()).plusDays(1))
        val result = withContext(Dispatchers.IO) { Supabase.sync(prefs, workouts, days) }

        val zone = ZoneId.systemDefault()
        var others = 0
        for (type in RecordTypes.supported(client).filter { it.permission in granted }) {
            others += sendRecords(prefs, client, type, fromDay, LocalDate.now(zone).plusDays(1), zone)
        }

        prefs.lastSyncMillis = System.currentTimeMillis()
        val status = "Synced ${result.optInt("workouts")} workouts, ${result.optInt("days")} days and $others other entries at " +
            java.text.DateFormat.getDateTimeInstance().format(java.util.Date())
        prefs.lastStatus = status
        return status
    }

    /** Sends one record type for whole days and returns how many rows were stored. */
    private suspend fun sendRecords(
        prefs: Prefs, client: HealthConnectClient, type: RecordType<*>, from: LocalDate, to: LocalDate, zone: ZoneId
    ): Int {
        var sent = 0
        type.export(client, from, to, zone) { rows ->
            val none = JSONArray()
            val result = withContext(Dispatchers.IO) {
                if (type is SeriesType) Supabase.syncRecords(prefs, none, rows) else Supabase.syncRecords(prefs, rows, none)
            }
            sent += result.optInt("records") + result.optInt("series")
        }
        return sent
    }

    private const val CHUNK_DAYS = 30L
    private const val SERIES_CHUNK_DAYS = 7L
    private const val QUOTA_WAIT_MS = 60_000L
    private const val QUOTA_MAX_WAITS = 30

    /**
     * Sends everything Health Connect holds, newest first, in chunks. Progress is saved
     * after each chunk, so an interrupted import carries on where it stopped.
     */
    suspend fun importHistory(context: Context, onProgress: (String) -> Unit): String {
        val prefs = Prefs(context)
        if (!prefs.isConfigured) return "Add your Supabase URL and key first"
        val client = HealthData.client(context)
        val granted = client.permissionController.getGrantedPermissions()
        if (HealthData.READ_EXERCISE !in granted) return "Health Connect access not granted"
        if (HealthPermission.PERMISSION_READ_HEALTH_DATA_HISTORY !in granted) return "Access to past data not granted"

        val zone = ZoneId.systemDefault()
        val tomorrow = LocalDate.now(zone).plusDays(1)
        var oldest = tomorrow
        val first = waitingForQuota(onProgress) { HealthData.earliestDay(client, granted) } ?: tomorrow
        oldest = minOf(oldest, first)
        var end = if (prefs.historyEndDay >= 0) LocalDate.ofEpochDay(prefs.historyEndDay) else tomorrow
        var workouts = 0
        var days = 0
        while (end > first) {
            val start = maxOf(end.minusDays(CHUNK_DAYS), first)
            onProgress("Importing $start to ${end.minusDays(1)} (oldest data: $first)\n$workouts workouts and $days days so far. Keep the app open.")
            val chunkEnd = end
            val result = waitingForQuota(onProgress) { sendChunk(prefs, client, granted, start, chunkEnd, zone) }
            workouts += result.optInt("workouts")
            days += result.optInt("days")
            end = start
            prefs.historyEndDay = end.toEpochDay()
        }

        val types = RecordTypes.supported(client).filter { it.permission in granted }
        var others = 0
        val found = mutableListOf<String>()
        for ((i, type) in types.withIndex()) {
            val label = type.name.replace('_', ' ')
            onProgress("Checking $label (${i + 1} of ${types.size}). Keep the app open.")
            val typeFirst = waitingForQuota(onProgress) { type.first(client) }?.atZone(zone)?.toLocalDate() ?: continue
            found += label
            oldest = minOf(oldest, typeFirst)
            val saved = prefs.historyEndDay(type.name)
            var typeEnd = if (saved >= 0) LocalDate.ofEpochDay(saved) else tomorrow
            while (typeEnd > typeFirst) {
                val start = maxOf(typeEnd.minusDays(if (type is SeriesType) SERIES_CHUNK_DAYS else CHUNK_DAYS), typeFirst)
                onProgress("Importing $label (${i + 1} of ${types.size}), $start to ${typeEnd.minusDays(1)}, " +
                    "oldest $typeFirst.\nKeep the app open.")
                val chunkEnd = typeEnd
                others += waitingForQuota(onProgress) { sendRecords(prefs, client, type, start, chunkEnd, zone) }
                typeEnd = start
                prefs.setHistoryEndDay(type.name, typeEnd.toEpochDay())
            }
        }

        prefs.clearHistoryProgress()
        if (oldest == tomorrow) return "Health Connect has no data to import"
        val status = "History import finished: $workouts workouts, $days days and $others other entries, back to $oldest.\n" +
            "Found: ${found.joinToString()}"
        prefs.lastStatus = status
        return status
    }

    private suspend fun sendChunk(
        prefs: Prefs, client: HealthConnectClient, granted: Set<String>,
        start: LocalDate, end: LocalDate, zone: ZoneId
    ): JSONObject {
        val workouts = HealthData.readWorkouts(
            client, granted, start.atStartOfDay(zone).toInstant(), end.atStartOfDay(zone).toInstant()
        )
        val days = HealthData.readDays(client, granted, start, end)
        return withContext(Dispatchers.IO) { Supabase.sync(prefs, workouts, days) }
    }

    /** Health Connect limits how fast apps may read; its quota refills over time, so wait and retry. */
    private suspend fun <T> waitingForQuota(onProgress: (String) -> Unit, block: suspend () -> T): T {
        var waits = 0
        while (true) {
            try {
                return block()
            } catch (e: Exception) {
                val overQuota = generateSequence<Throwable>(e) { it.cause }.take(5).any {
                    val m = it.message.orEmpty()
                    m.contains("quota", ignoreCase = true) || m.contains("rate limit", ignoreCase = true)
                }
                if (!overQuota || ++waits > QUOTA_MAX_WAITS) throw e
            }
            onProgress("Health Connect asked the app to slow down. Continuing in a minute; keep the app open.")
            delay(QUOTA_WAIT_MS)
        }
    }
}
