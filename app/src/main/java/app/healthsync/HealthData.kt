package app.healthsync

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.aggregate.AggregateMetric
import androidx.health.connect.client.request.AggregateGroupByPeriodRequest
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.Period
import java.time.ZoneId
import kotlin.reflect.KClass

object HealthData {
    private const val PROVIDER = "com.google.android.apps.healthdata"

    val READ_EXERCISE = HealthPermission.getReadPermission(ExerciseSessionRecord::class)
    val READ_HR = HealthPermission.getReadPermission(HeartRateRecord::class)
    val READ_STEPS = HealthPermission.getReadPermission(StepsRecord::class)
    val READ_ACTIVE = HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class)
    val READ_TOTAL = HealthPermission.getReadPermission(TotalCaloriesBurnedRecord::class)
    val READ_DISTANCE = HealthPermission.getReadPermission(DistanceRecord::class)

    val DATA_PERMISSIONS = setOf(READ_EXERCISE, READ_HR, READ_STEPS, READ_ACTIVE, READ_TOTAL, READ_DISTANCE)

    fun sdkStatus(context: Context): Int = HealthConnectClient.getSdkStatus(context, PROVIDER)

    fun client(context: Context) = HealthConnectClient.getOrCreate(context)

    /** Data permissions plus background and history reads where the phone supports them. */
    fun permissionsToRequest(client: HealthConnectClient): Set<String> {
        val extra = mutableSetOf<String>()
        val f = client.features
        if (f.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND) ==
            HealthConnectFeatures.FEATURE_STATUS_AVAILABLE
        ) extra += HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND
        if (f.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_HISTORY) ==
            HealthConnectFeatures.FEATURE_STATUS_AVAILABLE
        ) extra += HealthPermission.PERMISSION_READ_HEALTH_DATA_HISTORY
        return DATA_PERMISSIONS + RecordTypes.supported(client).map { it.permission } + extra
    }

    fun historySupported(client: HealthConnectClient): Boolean =
        HealthPermission.PERMISSION_READ_HEALTH_DATA_HISTORY in permissionsToRequest(client)

    /** Local day of the oldest workout or daily-total record the app may read, or null if there is none. */
    suspend fun earliestDay(client: HealthConnectClient, granted: Set<String>): LocalDate? {
        val oldest = listOfNotNull(
            if (READ_EXERCISE in granted) firstRecord(client, ExerciseSessionRecord::class)?.startTime else null,
            if (READ_STEPS in granted) firstRecord(client, StepsRecord::class)?.startTime else null,
            if (READ_ACTIVE in granted) firstRecord(client, ActiveCaloriesBurnedRecord::class)?.startTime else null,
            if (READ_TOTAL in granted) firstRecord(client, TotalCaloriesBurnedRecord::class)?.startTime else null,
            if (READ_DISTANCE in granted) firstRecord(client, DistanceRecord::class)?.startTime else null,
        ).minOrNull()
        return oldest?.atZone(ZoneId.systemDefault())?.toLocalDate()
    }

    private suspend fun <T : Record> firstRecord(client: HealthConnectClient, type: KClass<T>): T? =
        client.readRecords(
            ReadRecordsRequest(
                recordType = type,
                timeRangeFilter = TimeRangeFilter.between(Instant.EPOCH, Instant.now()),
                ascendingOrder = true,
                pageSize = 1
            )
        ).records.firstOrNull()

    private fun metricsFor(granted: Set<String>): Set<AggregateMetric<*>> = buildSet {
        if (READ_HR in granted) { add(HeartRateRecord.BPM_AVG); add(HeartRateRecord.BPM_MIN); add(HeartRateRecord.BPM_MAX) }
        if (READ_STEPS in granted) add(StepsRecord.COUNT_TOTAL)
        if (READ_ACTIVE in granted) add(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL)
        if (READ_TOTAL in granted) add(TotalCaloriesBurnedRecord.ENERGY_TOTAL)
        if (READ_DISTANCE in granted) add(DistanceRecord.DISTANCE_TOTAL)
    }

    /** Workouts that started in [from, to), one JSON object per Health Connect session. */
    suspend fun readWorkouts(client: HealthConnectClient, granted: Set<String>, from: Instant, to: Instant): JSONArray {
        val out = JSONArray()
        if (READ_EXERCISE !in granted) return out
        val metrics = metricsFor(granted)
        var pageToken: String? = null
        do {
            val resp = client.readRecords(
                ReadRecordsRequest(
                    recordType = ExerciseSessionRecord::class,
                    timeRangeFilter = TimeRangeFilter.between(from, to),
                    pageToken = pageToken
                )
            )
            for (s in resp.records) {
                val o = JSONObject()
                    .put("id", s.metadata.id)
                    .put("exercise_type", s.exerciseType)
                    .put("exercise_name", exerciseName(s.exerciseType))
                    .put("title", s.title ?: JSONObject.NULL)
                    .put("notes", s.notes ?: JSONObject.NULL)
                    .put("start_time", s.startTime.toString())
                    .put("end_time", s.endTime.toString())
                    .put("duration_min", (s.endTime.toEpochMilli() - s.startTime.toEpochMilli()) / 60000.0)
                    .put("source_app", s.metadata.dataOrigin.packageName)
                    .put("last_modified", s.metadata.lastModifiedTime.toString())
                if (metrics.isNotEmpty()) {
                    val a = client.aggregate(AggregateRequest(metrics, TimeRangeFilter.between(s.startTime, s.endTime)))
                    a[HeartRateRecord.BPM_AVG]?.let { o.put("avg_hr", it) }
                    a[HeartRateRecord.BPM_MIN]?.let { o.put("min_hr", it) }
                    a[HeartRateRecord.BPM_MAX]?.let { o.put("max_hr", it) }
                    a[StepsRecord.COUNT_TOTAL]?.let { o.put("steps", it) }
                    a[ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL]?.let { o.put("active_kcal", it.inKilocalories) }
                    a[TotalCaloriesBurnedRecord.ENERGY_TOTAL]?.let { o.put("total_kcal", it.inKilocalories) }
                    a[DistanceRecord.DISTANCE_TOTAL]?.let { o.put("distance_m", it.inMeters) }
                }
                out.put(o)
            }
            pageToken = resp.pageToken
        } while (pageToken != null)
        return out
    }

    /** Daily totals (steps, calories, distance) for each local day from [fromDay] up to, not including, [endDay]. Days without data are left out. */
    suspend fun readDays(client: HealthConnectClient, granted: Set<String>, fromDay: LocalDate, endDay: LocalDate): JSONArray {
        val out = JSONArray()
        val metrics = metricsFor(granted) - setOf(HeartRateRecord.BPM_AVG, HeartRateRecord.BPM_MIN, HeartRateRecord.BPM_MAX)
        if (metrics.isEmpty()) return out
        val groups = client.aggregateGroupByPeriod(
            AggregateGroupByPeriodRequest(
                metrics = metrics,
                timeRangeFilter = TimeRangeFilter.between(
                    fromDay.atStartOfDay(),
                    endDay.atStartOfDay()
                ),
                timeRangeSlicer = Period.ofDays(1)
            )
        )
        for (g in groups) {
            val r = g.result
            val o = JSONObject().put("day", g.startTime.toLocalDate().toString())
            r[StepsRecord.COUNT_TOTAL]?.let { o.put("steps", it) }
            r[ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL]?.let { o.put("active_kcal", it.inKilocalories) }
            r[TotalCaloriesBurnedRecord.ENERGY_TOTAL]?.let { o.put("total_kcal", it.inKilocalories) }
            r[DistanceRecord.DISTANCE_TOTAL]?.let { o.put("distance_m", it.inMeters) }
            if (o.length() > 1) out.put(o)
        }
        return out
    }

    private val NAMES = mapOf(
        ExerciseSessionRecord.EXERCISE_TYPE_OTHER_WORKOUT to "other",
        ExerciseSessionRecord.EXERCISE_TYPE_WALKING to "walking",
        ExerciseSessionRecord.EXERCISE_TYPE_RUNNING to "running",
        ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL to "treadmill",
        ExerciseSessionRecord.EXERCISE_TYPE_BIKING to "cycling",
        ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY to "stationary bike",
        ExerciseSessionRecord.EXERCISE_TYPE_HIKING to "hiking",
        ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL to "pool swim",
        ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_OPEN_WATER to "open water swim",
        ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING to "strength training",
        ExerciseSessionRecord.EXERCISE_TYPE_WEIGHTLIFTING to "weightlifting",
        ExerciseSessionRecord.EXERCISE_TYPE_CALISTHENICS to "calisthenics",
        ExerciseSessionRecord.EXERCISE_TYPE_HIGH_INTENSITY_INTERVAL_TRAINING to "HIIT",
        ExerciseSessionRecord.EXERCISE_TYPE_ELLIPTICAL to "elliptical",
        ExerciseSessionRecord.EXERCISE_TYPE_ROWING_MACHINE to "rowing machine",
        ExerciseSessionRecord.EXERCISE_TYPE_STAIR_CLIMBING_MACHINE to "stair machine",
        ExerciseSessionRecord.EXERCISE_TYPE_YOGA to "yoga",
        ExerciseSessionRecord.EXERCISE_TYPE_PILATES to "pilates",
        ExerciseSessionRecord.EXERCISE_TYPE_STRETCHING to "stretching",
        ExerciseSessionRecord.EXERCISE_TYPE_DANCING to "dancing",
        ExerciseSessionRecord.EXERCISE_TYPE_SOCCER to "football",
        ExerciseSessionRecord.EXERCISE_TYPE_TENNIS to "tennis",
        ExerciseSessionRecord.EXERCISE_TYPE_BADMINTON to "badminton",
        ExerciseSessionRecord.EXERCISE_TYPE_BOXING to "boxing",
        ExerciseSessionRecord.EXERCISE_TYPE_MARTIAL_ARTS to "martial arts",
    )

    fun exerciseName(type: Int): String = NAMES[type] ?: "type_$type"
}
