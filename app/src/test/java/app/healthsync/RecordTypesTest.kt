package app.healthsync

import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Mass
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class RecordTypesTest {
    private val t = Instant.parse("2026-01-01T17:00:00Z")

    @Suppress("UNCHECKED_CAST")
    private fun <T : RecordType<*>> type(name: String) = RecordTypes.ALL.single { it.name == name } as T

    @Test fun namesAreUniqueAndPermissionsAreInTheManifest() {
        assertEquals(RecordTypes.ALL.size, RecordTypes.ALL.map { it.name }.toSet().size)
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val missing = RecordTypes.ALL.map { it.permission }.filter { "\"$it\"" !in manifest }
        assertTrue("Missing from manifest: $missing", missing.isEmpty())
    }

    @Test fun weightRow() {
        val row = type<SingleType<WeightRecord>>("weight")
            .row(WeightRecord(t, ZoneOffset.UTC, Mass.kilograms(81.5), Metadata.manualEntry()))
        assertEquals(81.5, row.getJSONObject("data").getDouble("weight_kg"), 1e-9)
        assertEquals("2026-01-01T17:00:00Z", row.getString("start_time"))
        assertTrue(row.isNull("end_time"))
    }

    @Test fun sleepStages() {
        val stage = SleepSessionRecord.Stage(t, t.plusSeconds(600), SleepSessionRecord.STAGE_TYPE_DEEP)
        val row = type<SingleType<SleepSessionRecord>>("sleep_session").row(
            SleepSessionRecord(t, null, t.plusSeconds(3600), null, Metadata.manualEntry(), stages = listOf(stage))
        )
        val data = row.getJSONObject("data")
        assertEquals(60.0, data.getDouble("duration_min"), 0.0)
        assertEquals("deep", data.getJSONArray("stages").getJSONObject(0).getString("stage"))
    }

    @Test fun heartRateIsGroupedByLocalDay() {
        val days = mutableMapOf<Pair<LocalDate, String>, JSONArray>()
        val record = HeartRateRecord(
            t, null, t.plusSeconds(60), null, listOf(HeartRateRecord.Sample(t, 72)), Metadata.manualEntry()
        )
        type<SeriesType<HeartRateRecord>>("heart_rate").collect(listOf(record), ZoneId.of("Asia/Singapore"), days)
        assertEquals(LocalDate.parse("2026-01-02"), days.keys.single().first)
        assertEquals("[[${t.epochSecond},72]]", days.values.single().toString())
    }
}
