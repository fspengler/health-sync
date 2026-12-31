package app.healthsync

import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.health.connect.client.HealthConnectClient
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/** Dashboard: today's calories, food and exercise, plus charts for the last 7, 14 or 30 days. */
class MainActivity : ComponentActivity() {
    private lateinit var prefs: Prefs
    private lateinit var content: LinearLayout
    private lateinit var status: TextView
    private var loadJob: Job? = null
    private val nf: NumberFormat = NumberFormat.getIntegerInstance()

    private val cText by lazy { getColor(R.color.widget_text) }
    private val cSub by lazy { getColor(R.color.widget_subtext) }
    private val cCard by lazy { getColor(R.color.widget_bg) }
    private val cAccent by lazy { getColor(R.color.ring_kcal) }
    private val cOver by lazy { getColor(R.color.ring_over) }
    private val cProtein by lazy { getColor(R.color.macro_protein) }
    private val cCarbs by lazy { getColor(R.color.macro_carbs) }
    private val cFat by lazy { getColor(R.color.macro_fat) }
    private val cPending by lazy { getColor(R.color.widget_pending) }
    private val cTrack by lazy { getColor(R.color.widget_track) }

    private fun px(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(12), px(16), px(24))
        }
        status = text("", 12f, cSub)
        setInsetContentView(ScrollView(this).apply { addView(content); isFillViewport = true })
        render(cached("today"), cached("dash"))
    }

    override fun onResume() {
        super.onResume()
        load(syncFirst = true)
    }

    // ---------- data ----------

    private fun cached(key: String): JSONObject? =
        prefs.dashboardCache.takeIf { it.isNotBlank() }?.let { runCatching { JSONObject(it).optJSONObject(key) }.getOrNull() }

    /** Syncs Health Connect (when allowed), then fetches today and the chart range. */
    private fun load(syncFirst: Boolean) {
        if (loadJob?.isActive == true) return
        if (!prefs.isConfigured) { render(null, null); return }
        loadJob = lifecycleScope.launch {
            status.text = if (syncFirst) "Syncing…" else "Loading…"
            try {
                if (syncFirst && HealthData.sdkStatus(this@MainActivity) == HealthConnectClient.SDK_AVAILABLE) {
                    val granted = HealthData.client(this@MainActivity).permissionController.getGrantedPermissions()
                    if (HealthData.READ_EXERCISE in granted) {
                        SyncWorker.schedule(this@MainActivity)
                        runCatching { Syncer.run(this@MainActivity) }
                    }
                }
                val day = LocalDate.now().toString()
                val (today, dash) = withContext(Dispatchers.IO) {
                    Supabase.today(prefs, day) to Supabase.dashboard(prefs, day, prefs.dashboardDays)
                }
                prefs.dashboardCache = JSONObject().put("today", today).put("dash", dash).toString()
                prefs.widgetCache = today.toString()
                prefs.widgetUpdatedMillis = System.currentTimeMillis()
                prefs.widgetError = ""
                withContext(Dispatchers.IO) { WidgetRenderer.renderAll(applicationContext) }
                render(today, dash)
                status.text = "Updated " + DateTimeFormatter.ofPattern("HH:mm").format(java.time.LocalTime.now())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status.text = "Couldn't update: ${e.message}"
            }
        }
    }

    // ---------- layout ----------

    private fun render(today: JSONObject?, dash: JSONObject?) {
        content.removeAllViews()
        content.addView(header())
        if (!prefs.isConfigured) {
            content.addView(card("Set up", listOf(
                text("Paste your Supabase publishable key in Settings, then allow Health Connect access.", 14f, cText),
                pillButton("Open settings") { startActivity(Intent(this, SettingsActivity::class.java)) }
            )))
            return
        }
        content.addView(status)
        val fresh = today?.optString("day") == LocalDate.now().toString()
        content.addView(caloriesCard(today.takeIf { fresh }))
        content.addView(foodCard(today.takeIf { fresh }))
        content.addView(exerciseCard(today.takeIf { fresh }))
        content.addView(rangePicker())
        if (dash != null) {
            content.addView(caloriesChart(dash))
            content.addView(exerciseChart(dash))
            content.addView(stepsChart(dash))
            content.addView(bodyCard(dash))
        }
    }

    private fun header(): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(px(4), px(4), 0, px(8))
        addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(text("Today", 26f, cText, bold = true))
            addView(text(LocalDate.now().format(DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.getDefault())), 13f, cSub))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(chip("Sync", selected = false) { load(syncFirst = true) })
        addView(chip("Settings", selected = false) {
            startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
        }.also { (it.layoutParams as? LinearLayout.LayoutParams)?.marginStart = px(8) })
    }

    private fun caloriesCard(today: JSONObject?): View {
        val target = today?.optJSONObject("target")
        val totals = today?.optJSONObject("totals")
        val tKcal = target?.optInt("kcal", 1850) ?: 1850
        val allowance = target?.optInt("allowance", 0) ?: 0
        val exercise = target?.optInt("exercise_kcal", 0) ?: 0
        val kcal = totals?.optDouble("kcal", 0.0)?.roundToInt() ?: 0
        val left = tKcal - kcal
        val ring = RingView(this).apply {
            fraction = if (tKcal > 0) kcal.toFloat() / tKcal else 0f
            arcColor = if (left < 0) cOver else cAccent
            big = nf.format(if (left < 0) -left else left)
            small = if (left < 0) "kcal over" else "kcal left"
        }
        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(statRow("Eaten", "${nf.format(kcal)} kcal"))
            addView(statRow("Target", "${nf.format(tKcal)} kcal"))
            if (allowance > 0 || exercise > 0) addView(statRow("Exercise", "+${nf.format(allowance)} of ${nf.format(exercise)} burned"))
            addView(macroBar("Protein", totals, "protein_g", target, 150, R.drawable.bar_protein))
            addView(macroBar("Carbs", totals, "carbs_g", target, 190, R.drawable.bar_carbs))
            addView(macroBar("Fat", totals, "fat_g", target, 55, R.drawable.bar_fat))
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(ring, LinearLayout.LayoutParams(px(132), px(132)))
            addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = px(16) })
        }
        val note = text("Exercise adds half of the calories your workouts burned, up to 400 kcal, mostly as carbs.", 11f, cSub)
        return card("Calories", listOf(row, note))
    }

    private fun foodCard(today: JSONObject?): View {
        val rows = mutableListOf<View>()
        val pending = today?.optJSONArray("pending") ?: JSONArray()
        for (i in 0 until pending.length()) {
            rows += itemRow(pending.getJSONObject(i).optString("text"), "Pending", cPending)
        }
        val items = today?.optJSONArray("items") ?: JSONArray()
        val byMeal = linkedMapOf<String, MutableList<JSONObject>>()
        for (i in items.length() - 1 downTo 0) {
            val o = items.getJSONObject(i)
            byMeal.getOrPut(o.optString("meal").ifBlank { "other" }) { mutableListOf() } += o
        }
        byMeal.forEach { (meal, list) ->
            val sum = list.sumOf { it.optDouble("kcal", 0.0) }.roundToInt()
            rows += LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, px(8), 0, px(2))
                addView(text(meal.replaceFirstChar { it.uppercase() }, 13f, cText, bold = true),
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(text("${nf.format(sum)} kcal", 13f, cSub, bold = true))
            }
            list.forEach { rows += itemRow(it.optString("food"), "${nf.format(it.optDouble("kcal", 0.0).roundToInt())} kcal", cSub) }
        }
        if (rows.isEmpty()) rows += text("Nothing logged yet today.", 14f, cSub)
        rows += pillButton("+ Log food") { startActivity(Intent(this, QuickAddActivity::class.java)) }
        return card("Food", rows)
    }

    private fun exerciseCard(today: JSONObject?): View {
        val rows = mutableListOf<View>()
        val ws = today?.optJSONArray("workouts") ?: JSONArray()
        for (i in 0 until ws.length()) rows += workoutRow(ws.getJSONObject(i), showDay = false)
        if (rows.isEmpty()) rows += text("No workouts synced today.", 14f, cSub)
        return card("Exercise", rows)
    }

    private fun rangePicker(): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(px(4), px(14), 0, px(2))
        addView(text("Trends", 18f, cText, bold = true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        listOf(7, 14, 30).forEach { d ->
            addView(chip("${d}d", selected = prefs.dashboardDays == d) {
                prefs.dashboardDays = d
                load(syncFirst = false)
            }.also { (it.layoutParams as? LinearLayout.LayoutParams)?.marginStart = px(6) })
        }
    }

    private fun days(dash: JSONObject): List<JSONObject> {
        val a = dash.optJSONArray("days") ?: JSONArray()
        return (0 until a.length()).map { a.getJSONObject(it) }
    }

    private fun dayLabel(d: JSONObject): String =
        runCatching { LocalDate.parse(d.optString("day")).dayOfMonth.toString() }.getOrDefault("")

    private fun caloriesChart(dash: JSONObject): View {
        val ds = days(dash)
        val chart = BarChartView(this).apply {
            bars = ds.map { d ->
                val p = d.optDouble("protein_g", 0.0).toFloat() * 4
                val c = d.optDouble("carbs_g", 0.0).toFloat() * 4
                val f = d.optDouble("fat_g", 0.0).toFloat() * 9
                val eaten = d.optDouble("eaten_kcal", 0.0).toFloat()
                // Scale the macro split to the logged calories so bar height matches what was eaten.
                val scale = if (p + c + f > 0f) eaten / (p + c + f) else 0f
                BarChartView.Bar(dayLabel(d), listOf(p * scale to cProtein, c * scale to cCarbs, f * scale to cFat),
                    d.optJSONObject("target")?.optInt("kcal")?.toFloat())
            }
        }
        val logged = ds.filter { it.optDouble("eaten_kcal", 0.0) > 0 }
        val avgEaten = if (logged.isEmpty()) 0 else logged.sumOf { it.optDouble("eaten_kcal", 0.0) }.div(logged.size).roundToInt()
        val avgTarget = if (logged.isEmpty()) 0 else logged.sumOf { it.optJSONObject("target")?.optInt("kcal") ?: 0 }.div(logged.size)
        val summary = if (logged.isEmpty()) "No food logged in this range."
            else "Average ${nf.format(avgEaten)} kcal eaten vs ${nf.format(avgTarget)} target, on ${logged.size} logged days."
        return card("Calories eaten", listOf(
            chart.sized(160), legend(listOf("Protein" to cProtein, "Carbs" to cCarbs, "Fat" to cFat, "Target" to cText)),
            text(summary, 12f, cSub)
        ))
    }

    private fun exerciseChart(dash: JSONObject): View {
        val ds = days(dash)
        val chart = BarChartView(this).apply {
            bars = ds.map { d ->
                BarChartView.Bar(dayLabel(d), listOf((d.optJSONObject("target")?.optInt("exercise_kcal") ?: 0).toFloat() to cAccent))
            }
        }
        val rows = mutableListOf<View>(chart.sized(130))
        val total = ds.sumOf { it.optJSONObject("target")?.optInt("exercise_kcal") ?: 0 }
        rows += text("${nf.format(total)} kcal burned in workouts in this range.", 12f, cSub)
        val ws = dash.optJSONArray("workouts") ?: JSONArray()
        for (i in 0 until minOf(ws.length(), 8)) rows += workoutRow(ws.getJSONObject(i), showDay = true)
        return card("Workouts", rows)
    }

    private fun stepsChart(dash: JSONObject): View {
        val ds = days(dash)
        val chart = BarChartView(this).apply {
            bars = ds.map { d -> BarChartView.Bar(dayLabel(d), listOf(d.optDouble("steps", 0.0).toFloat() to cCarbs)) }
        }
        val withSteps = ds.filter { it.optDouble("steps", 0.0) > 0 }
        val avg = if (withSteps.isEmpty()) 0 else withSteps.sumOf { it.optDouble("steps", 0.0) }.div(withSteps.size).roundToInt()
        return card("Steps", listOf(chart.sized(120), text("Average ${nf.format(avg)} steps a day.", 12f, cSub)))
    }

    private fun bodyCard(dash: JSONObject): View {
        val rows = mutableListOf<View>()
        fun series(key: String, field: String): Pair<List<Float>, List<String>> {
            val a = dash.optJSONArray(key) ?: JSONArray()
            return (0 until a.length()).map { a.getJSONObject(it).optDouble(field).toFloat() } to
                (0 until a.length()).map { a.getJSONObject(it).optString("day") }
        }
        val (kg, kgDays) = series("weight", "kg")
        if (kg.isNotEmpty()) {
            rows += statRow("Weight", "${kg.last()} kg (${shortDate(kgDays.last())})")
            rows += LineChartView(this).apply {
                points = kg; lineColor = cAccent; firstLabel = shortDate(kgDays.first()); lastLabel = shortDate(kgDays.last())
            }.sized(110)
        }
        val (bf, bfDays) = series("body_fat", "pct")
        if (bf.isNotEmpty()) {
            rows += statRow("Body fat", "${bf.last()}% (${shortDate(bfDays.last())})")
            rows += LineChartView(this).apply {
                points = bf; lineColor = cFat; firstLabel = shortDate(bfDays.first()); lastLabel = shortDate(bfDays.last())
            }.sized(110)
        }
        if (rows.isEmpty()) rows += text("No weight or body fat readings in the last 6 months.", 14f, cSub)
        return card("Body (last 6 months)", rows)
    }

    // ---------- small pieces ----------

    private fun shortDate(iso: String): String =
        runCatching { LocalDate.parse(iso).format(DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())) }.getOrDefault(iso)

    private fun workoutRow(w: JSONObject, showDay: Boolean): View {
        val start = runCatching { Instant.parse(w.optString("start")).atZone(ZoneId.systemDefault()) }.getOrNull()
        val whenText = start?.format(DateTimeFormatter.ofPattern(if (showDay) "d MMM HH:mm" else "HH:mm")) ?: ""
        val name = w.optString("name").replaceFirstChar { it.uppercase() }
        val bits = mutableListOf("${w.optInt("duration_min")} min")
        val km = w.optDouble("distance_m", 0.0) / 1000
        if (km >= 0.1) bits += String.format(Locale.getDefault(), "%.1f km", km)
        if (w.optInt("avg_hr", 0) > 0) bits += "${w.optInt("avg_hr")} bpm"
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, px(6), 0, px(6))
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(text(name, 14f, cText, bold = true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(text("${nf.format(w.optInt("kcal"))} kcal", 14f, cText))
            })
            addView(text("$whenText · ${bits.joinToString(" · ")}", 12f, cSub))
        }
    }

    private fun itemRow(name: String, right: String, rightColor: Int): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, px(3), 0, px(3))
        addView(text(name, 14f, cText).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(text(right, 14f, rightColor).apply { setPadding(px(8), 0, 0, 0) })
    }

    private fun statRow(label: String, value: String): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, px(2), 0, px(2))
        addView(text(label, 13f, cSub), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(text(value, 13f, cText, bold = true))
    }

    private fun macroBar(label: String, totals: JSONObject?, key: String, target: JSONObject?, fallback: Int, drawable: Int): View {
        val v = totals?.optDouble(key, 0.0)?.roundToInt() ?: 0
        val t = target?.optInt(key, fallback) ?: fallback
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, px(6), 0, 0)
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(text(label, 12f, cText), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(text("$v / $t g", 12f, cSub))
            })
            addView(ProgressBar(this@MainActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = if (t > 0) minOf(100, v * 100 / t) else 0
                progressDrawable = getDrawable(drawable)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(7)).apply { topMargin = px(3) })
        }
    }

    private fun legend(items: List<Pair<String, Int>>): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, px(6), 0, px(2))
        items.forEach { (name, color) ->
            addView(View(this@MainActivity).apply {
                background = GradientDrawable().apply { cornerRadius = px(3).toFloat(); setColor(color) }
            }, LinearLayout.LayoutParams(px(10), px(10)).apply { gravity = Gravity.CENTER_VERTICAL; marginEnd = px(4) })
            addView(text(name, 11f, cSub).apply { setPadding(0, 0, px(12), 0) })
        }
    }

    private fun card(title: String, children: List<View>): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply { cornerRadius = px(20).toFloat(); setColor(cCard) }
        setPadding(px(16), px(14), px(16), px(14))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = px(12) }
        addView(text(title, 15f, cText, bold = true).apply { setPadding(0, 0, 0, px(8)) })
        children.forEach { addView(it) }
    }

    private fun View.sized(heightDp: Int): View = apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(heightDp))
    }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun chip(label: String, selected: Boolean, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 13f
        gravity = Gravity.CENTER
        setPadding(px(12), px(6), px(12), px(6))
        setTextColor(if (selected) android.graphics.Color.WHITE else cText)
        background = GradientDrawable().apply {
            cornerRadius = px(100).toFloat()
            if (selected) setColor(cAccent) else { setColor(cCard); setStroke(px(1), cTrack) }
        }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        setOnClickListener { onClick() }
    }

    private fun pillButton(label: String, onClick: () -> Unit): View = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
        text = label
        isAllCaps = false
        setTextColor(android.graphics.Color.WHITE)
        background = GradientDrawable().apply { cornerRadius = px(100).toFloat(); setColor(cAccent) }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(44)).apply { topMargin = px(10) }
        setOnClickListener { onClick() }
    }
}
