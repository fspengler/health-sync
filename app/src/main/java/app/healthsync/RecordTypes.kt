package app.healthsync

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.*
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.reflect.KClass

/** One Health Connect record type and how to turn its records into rows for Supabase. */
sealed class RecordType<T : Record>(
    val name: String,
    val kclass: KClass<T>,
    /** HealthConnectFeatures constant the phone must support, or null if always available. */
    val feature: Int?,
    val start: (T) -> Instant,
) {
    val permission: String = HealthPermission.getReadPermission(kclass)

    suspend fun first(client: HealthConnectClient): Instant? = client.readRecords(
        ReadRecordsRequest(kclass, TimeRangeFilter.between(Instant.EPOCH, Instant.now()), ascendingOrder = true, pageSize = 1)
    ).records.firstOrNull()?.let(start)

    protected suspend fun forEachPage(client: HealthConnectClient, from: Instant, to: Instant, use: suspend (List<T>) -> Unit) {
        var token: String? = null
        do {
            val resp = client.readRecords(
                ReadRecordsRequest(kclass, TimeRangeFilter.between(from, to), pageToken = token)
            )
            use(resp.records)
            token = resp.pageToken
        } while (token != null)
    }

    /** Reads whole local days from [from] up to, not including, [to] and passes rows to [send] in batches. */
    abstract suspend fun export(
        client: HealthConnectClient, from: LocalDate, to: LocalDate, zone: ZoneId, send: suspend (JSONArray) -> Unit
    )
}

/** Types stored one row per record in health.records. */
class SingleType<T : Record>(
    name: String, kclass: KClass<T>, feature: Int?, start: (T) -> Instant,
    private val end: (T) -> Instant?,
    private val fields: JSONObject.(T) -> Unit,
) : RecordType<T>(name, kclass, feature, start) {

    fun row(r: T): JSONObject = JSONObject()
        .put("type", name)
        .put("id", r.metadata.id)
        .put("start_time", start(r).toString())
        .put("end_time", end(r)?.toString() ?: JSONObject.NULL)
        .put("data", JSONObject().apply { fields(r) })
        .put("source_app", r.metadata.dataOrigin.packageName)
        .put("last_modified", r.metadata.lastModifiedTime.toString())

    override suspend fun export(
        client: HealthConnectClient, from: LocalDate, to: LocalDate, zone: ZoneId, send: suspend (JSONArray) -> Unit
    ) = forEachPage(client, from.atStartOfDay(zone).toInstant(), to.atStartOfDay(zone).toInstant()) { page ->
        page.chunked(200).forEach { part -> send(JSONArray().apply { part.forEach { put(row(it)) } }) }
    }
}

/** High-volume types packed into one row per day and source app in health.daily_series. */
class SeriesType<T : Record>(
    name: String, kclass: KClass<T>, val unit: String, start: (T) -> Instant,
    private val points: (T) -> List<JSONArray>,
) : RecordType<T>(name, kclass, null, start) {

    /** Adds [records] to [days], keyed by local day and source app. */
    fun collect(records: List<T>, zone: ZoneId, days: MutableMap<Pair<LocalDate, String>, JSONArray>) {
        for (r in records) {
            val key = start(r).atZone(zone).toLocalDate() to r.metadata.dataOrigin.packageName
            val list = days.getOrPut(key) { JSONArray() }
            points(r).forEach { list.put(it) }
        }
    }

    override suspend fun export(
        client: HealthConnectClient, from: LocalDate, to: LocalDate, zone: ZoneId, send: suspend (JSONArray) -> Unit
    ) {
        val days = sortedMapOf<Pair<LocalDate, String>, JSONArray>(compareBy({ it.first }, { it.second }))
        forEachPage(client, from.atStartOfDay(zone).toInstant(), to.atStartOfDay(zone).toInstant()) { collect(it, zone, days) }
        for ((key, list) in days) {
            // A record that began before [from] would leave that earlier day incomplete, so skip it.
            if (key.first < from || key.first >= to || list.length() == 0) continue
            send(
                JSONArray().put(
                    JSONObject().put("type", name).put("day", key.first.toString())
                        .put("source_app", key.second).put("unit", unit).put("points", list)
                )
            )
        }
    }
}

@OptIn(androidx.health.connect.client.feature.ExperimentalMindfulnessSessionApi::class)
object RecordTypes {
    private inline fun <reified T : Record> instant(
        name: String, noinline time: (T) -> Instant, noinline fields: JSONObject.(T) -> Unit
    ) = SingleType(name, T::class, null, time, { null }, fields)

    private inline fun <reified T : Record> interval(
        name: String, noinline start: (T) -> Instant, noinline end: (T) -> Instant, feature: Int? = null,
        noinline fields: JSONObject.(T) -> Unit
    ) = SingleType(name, T::class, feature, start, end, fields)

    private inline fun <reified T : Record> amounts(
        name: String, unit: String, noinline start: (T) -> Instant, crossinline end: (T) -> Instant, crossinline value: (T) -> Number
    ) = SeriesType(name, T::class, unit, start) {
        listOf(JSONArray().put(start(it).epochSecond).put(end(it).epochSecond).put(value(it)))
    }

    private fun point(time: Instant, value: Number) = JSONArray().put(time.epochSecond).put(value)

    private fun <E> array(items: List<E>, fields: JSONObject.(E) -> Unit) =
        JSONArray().apply { items.forEach { put(JSONObject().apply { fields(it) }) } }

    private val SLEEP_STAGES = mapOf(
        SleepSessionRecord.STAGE_TYPE_AWAKE to "awake",
        SleepSessionRecord.STAGE_TYPE_SLEEPING to "sleeping",
        SleepSessionRecord.STAGE_TYPE_OUT_OF_BED to "out_of_bed",
        SleepSessionRecord.STAGE_TYPE_LIGHT to "light",
        SleepSessionRecord.STAGE_TYPE_DEEP to "deep",
        SleepSessionRecord.STAGE_TYPE_REM to "rem",
        SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED to "awake_in_bed",
    )

    // Whole numbers named *_code are Health Connect's own constants.
    val ALL: List<RecordType<*>> = listOf(
        // Body
        instant<WeightRecord>("weight", { it.time }) { put("weight_kg", it.weight.inKilograms) },
        instant<BodyFatRecord>("body_fat", { it.time }) { put("body_fat_percent", it.percentage.value) },
        instant<LeanBodyMassRecord>("lean_body_mass", { it.time }) { put("mass_kg", it.mass.inKilograms) },
        instant<BodyWaterMassRecord>("body_water_mass", { it.time }) { put("mass_kg", it.mass.inKilograms) },
        instant<BoneMassRecord>("bone_mass", { it.time }) { put("mass_kg", it.mass.inKilograms) },
        instant<HeightRecord>("height", { it.time }) { put("height_m", it.height.inMeters) },
        instant<BasalMetabolicRateRecord>("basal_metabolic_rate", { it.time }) {
            put("kcal_per_day", it.basalMetabolicRate.inKilocaloriesPerDay)
        },
        // Vitals
        instant<RestingHeartRateRecord>("resting_heart_rate", { it.time }) { put("bpm", it.beatsPerMinute) },
        instant<HeartRateVariabilityRmssdRecord>("heart_rate_variability", { it.time }) {
            put("rmssd_ms", it.heartRateVariabilityMillis)
        },
        instant<OxygenSaturationRecord>("oxygen_saturation", { it.time }) { put("spo2_percent", it.percentage.value) },
        instant<RespiratoryRateRecord>("respiratory_rate", { it.time }) { put("breaths_per_min", it.rate) },
        instant<Vo2MaxRecord>("vo2_max", { it.time }) {
            put("ml_per_min_per_kg", it.vo2MillilitersPerMinuteKilogram)
            put("measurement_method_code", it.measurementMethod)
        },
        instant<BloodPressureRecord>("blood_pressure", { it.time }) {
            put("systolic_mmhg", it.systolic.inMillimetersOfMercury)
            put("diastolic_mmhg", it.diastolic.inMillimetersOfMercury)
            put("body_position_code", it.bodyPosition)
            put("measurement_location_code", it.measurementLocation)
        },
        instant<BloodGlucoseRecord>("blood_glucose", { it.time }) {
            put("mmol_per_l", it.level.inMillimolesPerLiter)
            put("specimen_source_code", it.specimenSource)
            put("meal_type_code", it.mealType)
            put("relation_to_meal_code", it.relationToMeal)
        },
        instant<BodyTemperatureRecord>("body_temperature", { it.time }) {
            put("celsius", it.temperature.inCelsius)
            put("measurement_location_code", it.measurementLocation)
        },
        instant<BasalBodyTemperatureRecord>("basal_body_temperature", { it.time }) {
            put("celsius", it.temperature.inCelsius)
            put("measurement_location_code", it.measurementLocation)
        },
        interval<SkinTemperatureRecord>(
            "skin_temperature", { it.startTime }, { it.endTime }, HealthConnectFeatures.FEATURE_SKIN_TEMPERATURE
        ) { r ->
            put("baseline_celsius", r.baseline?.inCelsius)
            put("measurement_location_code", r.measurementLocation)
            put("deltas", array(r.deltas) { put("time", it.time.toString()); put("delta_celsius", it.delta.inCelsius) })
        },
        // Sleep and mind
        interval<SleepSessionRecord>("sleep_session", { it.startTime }, { it.endTime }) { r ->
            put("title", r.title)
            put("notes", r.notes)
            put("duration_min", (r.endTime.epochSecond - r.startTime.epochSecond) / 60.0)
            put("stages", array(r.stages) {
                put("stage", SLEEP_STAGES[it.stage] ?: "unknown")
                put("start", it.startTime.toString())
                put("end", it.endTime.toString())
            })
        },
        interval<MindfulnessSessionRecord>(
            "mindfulness_session", { it.startTime }, { it.endTime }, HealthConnectFeatures.FEATURE_MINDFULNESS_SESSION
        ) {
            put("session_type_code", it.mindfulnessSessionType)
            put("title", it.title)
            put("notes", it.notes)
        },
        // Food and drink
        interval<HydrationRecord>("hydration", { it.startTime }, { it.endTime }) { put("litres", it.volume.inLiters) },
        interval<NutritionRecord>("nutrition", { it.startTime }, { it.endTime }) { r ->
            put("name", r.name)
            put("meal_type_code", r.mealType)
            put("energy_kcal", r.energy?.inKilocalories)
            put("energy_from_fat_kcal", r.energyFromFat?.inKilocalories)
            mapOf(
                "biotin" to r.biotin, "caffeine" to r.caffeine, "calcium" to r.calcium, "chloride" to r.chloride,
                "cholesterol" to r.cholesterol, "chromium" to r.chromium, "copper" to r.copper,
                "dietary_fiber" to r.dietaryFiber, "folate" to r.folate, "folic_acid" to r.folicAcid,
                "iodine" to r.iodine, "iron" to r.iron, "magnesium" to r.magnesium, "manganese" to r.manganese,
                "molybdenum" to r.molybdenum, "monounsaturated_fat" to r.monounsaturatedFat, "niacin" to r.niacin,
                "pantothenic_acid" to r.pantothenicAcid, "phosphorus" to r.phosphorus,
                "polyunsaturated_fat" to r.polyunsaturatedFat, "potassium" to r.potassium, "protein" to r.protein,
                "riboflavin" to r.riboflavin, "saturated_fat" to r.saturatedFat, "selenium" to r.selenium,
                "sodium" to r.sodium, "sugar" to r.sugar, "thiamin" to r.thiamin,
                "total_carbohydrate" to r.totalCarbohydrate, "total_fat" to r.totalFat, "trans_fat" to r.transFat,
                "unsaturated_fat" to r.unsaturatedFat, "vitamin_a" to r.vitaminA, "vitamin_b12" to r.vitaminB12,
                "vitamin_b6" to r.vitaminB6, "vitamin_c" to r.vitaminC, "vitamin_d" to r.vitaminD,
                "vitamin_e" to r.vitaminE, "vitamin_k" to r.vitaminK, "zinc" to r.zinc,
            ).forEach { (name, mass) -> put("${name}_g", mass?.inGrams) }
        },
        // Cycle and reproductive health
        instant<MenstruationFlowRecord>("menstruation_flow", { it.time }) { put("flow_code", it.flow) },
        interval<MenstruationPeriodRecord>("menstruation_period", { it.startTime }, { it.endTime }) { },
        instant<IntermenstrualBleedingRecord>("intermenstrual_bleeding", { it.time }) { },
        instant<OvulationTestRecord>("ovulation_test", { it.time }) { put("result_code", it.result) },
        instant<CervicalMucusRecord>("cervical_mucus", { it.time }) {
            put("appearance_code", it.appearance)
            put("sensation_code", it.sensation)
        },
        instant<SexualActivityRecord>("sexual_activity", { it.time }) { put("protection_used_code", it.protectionUsed) },
        // Exercise details (totals per workout are in health.workouts)
        interval<ExerciseSessionRecord>("exercise_session", { it.startTime }, { it.endTime }) { r ->
            put("exercise_type_code", r.exerciseType)
            put("exercise_name", HealthData.exerciseName(r.exerciseType))
            put("title", r.title)
            put("notes", r.notes)
            put("planned_exercise_session_id", r.plannedExerciseSessionId)
            put("segments", array(r.segments) {
                put("segment_type_code", it.segmentType)
                put("repetitions", it.repetitions)
                put("start", it.startTime.toString())
                put("end", it.endTime.toString())
            })
            put("laps", array(r.laps) {
                put("start", it.startTime.toString())
                put("end", it.endTime.toString())
                put("length_m", it.length?.inMeters)
            })
        },
        interval<PlannedExerciseSessionRecord>(
            "planned_exercise_session", { it.startTime }, { it.endTime }, HealthConnectFeatures.FEATURE_PLANNED_EXERCISE
        ) { r ->
            put("exercise_type_code", r.exerciseType)
            put("exercise_name", HealthData.exerciseName(r.exerciseType))
            put("title", r.title)
            put("notes", r.notes)
            put("completed_exercise_session_id", r.completedExerciseSessionId)
            put("blocks", array(r.blocks) { b ->
                put("repetitions", b.repetitions)
                put("description", b.description)
                put("steps", array(b.steps) {
                    put("exercise_type_code", it.exerciseType)
                    put("phase_code", it.exercisePhase)
                    put("description", it.description)
                    put("completion_goal", it.completionGoal.toString())
                    put("performance_targets", JSONArray(it.performanceTargets.map { t -> t.toString() }))
                })
            })
        },
        // High volume, packed per day
        SeriesType("heart_rate", HeartRateRecord::class, "bpm", { it.startTime }) { r ->
            r.samples.map { point(it.time, it.beatsPerMinute) }
        },
        amounts<StepsRecord>("steps", "count", { it.startTime }, { it.endTime }) { it.count },
        amounts<DistanceRecord>("distance", "m", { it.startTime }, { it.endTime }) { it.distance.inMeters },
        amounts<ActiveCaloriesBurnedRecord>("active_calories", "kcal", { it.startTime }, { it.endTime }) { it.energy.inKilocalories },
        amounts<TotalCaloriesBurnedRecord>("total_calories", "kcal", { it.startTime }, { it.endTime }) { it.energy.inKilocalories },
        amounts<FloorsClimbedRecord>("floors_climbed", "floors", { it.startTime }, { it.endTime }) { it.floors },
        amounts<ElevationGainedRecord>("elevation_gained", "m", { it.startTime }, { it.endTime }) { it.elevation.inMeters },
        amounts<WheelchairPushesRecord>("wheelchair_pushes", "count", { it.startTime }, { it.endTime }) { it.count },
        SeriesType("speed", SpeedRecord::class, "m/s", { it.startTime }) { r ->
            r.samples.map { point(it.time, it.speed.inMetersPerSecond) }
        },
        SeriesType("power", PowerRecord::class, "W", { it.startTime }) { r ->
            r.samples.map { point(it.time, it.power.inWatts) }
        },
        SeriesType("steps_cadence", StepsCadenceRecord::class, "steps/min", { it.startTime }) { r ->
            r.samples.map { point(it.time, it.rate) }
        },
        SeriesType("cycling_cadence", CyclingPedalingCadenceRecord::class, "rpm", { it.startTime }) { r ->
            r.samples.map { point(it.time, it.revolutionsPerMinute) }
        },
    )

    fun supported(client: HealthConnectClient): List<RecordType<*>> = ALL.filter {
        it.feature == null ||
            client.features.getFeatureStatus(it.feature) == HealthConnectFeatures.FEATURE_STATUS_AVAILABLE
    }
}
