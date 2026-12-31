package app.healthsync

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.text.NumberFormat
import java.time.LocalDate
import java.util.Date
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object WidgetRenderer {
    private val nf: NumberFormat = NumberFormat.getIntegerInstance()

    private val ITEM_ROWS = intArrayOf(R.id.item_row_1, R.id.item_row_2, R.id.item_row_3, R.id.item_row_4, R.id.item_row_5)
    private val ITEM_NAMES = intArrayOf(R.id.item_name_1, R.id.item_name_2, R.id.item_name_3, R.id.item_name_4, R.id.item_name_5)
    private val ITEM_KCALS = intArrayOf(R.id.item_kcal_1, R.id.item_kcal_2, R.id.item_kcal_3, R.id.item_kcal_4, R.id.item_kcal_5)

    /** Fetches today's numbers from Supabase, caches them and redraws every placed widget. */
    fun refresh(context: Context) {
        val prefs = Prefs(context)
        if (prefs.isConfigured) {
            try {
                val today = Supabase.today(prefs, LocalDate.now().toString())
                prefs.widgetCache = today.toString()
                prefs.widgetUpdatedMillis = System.currentTimeMillis()
                prefs.widgetError = ""
            } catch (e: Exception) {
                prefs.widgetError = "Couldn't update"
            }
        }
        renderAll(context)
    }

    fun renderAll(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        val ids = manager.getAppWidgetIds(ComponentName(context, FoodWidget::class.java))
        if (ids.isEmpty()) return
        manager.updateAppWidget(ids, build(context))
    }

    private fun build(context: Context): RemoteViews {
        val prefs = Prefs(context)
        val data = prefs.widgetCache.takeIf { it.isNotBlank() }?.let { runCatching { JSONObject(it) }.getOrNull() }
        // A cached day other than today means nothing has loaded yet today: show today's target with zero eaten.
        val fresh = data?.optString("day") == LocalDate.now().toString()
        val small = fill(context, R.layout.widget_small, data, fresh, prefs, withItems = false)
        val large = fill(context, R.layout.widget_large, data, fresh, prefs, withItems = true)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            RemoteViews(mapOf(SizeF(170f, 100f) to small, SizeF(240f, 210f) to large))
        } else large
    }

    private fun fill(
        context: Context, layout: Int, data: JSONObject?, fresh: Boolean, prefs: Prefs, withItems: Boolean
    ): RemoteViews {
        val v = RemoteViews(context.packageName, layout)
        val target = data?.optJSONObject("target")
        val totals = if (fresh) data?.optJSONObject("totals") else null
        val tKcal = target?.optInt("kcal", 1850) ?: 1850
        val tP = target?.optInt("protein_g", 150) ?: 150
        val tC = target?.optInt("carbs_g", 190) ?: 190
        val tF = target?.optInt("fat_g", 55) ?: 55
        val kcal = totals?.optDouble("kcal", 0.0)?.roundToInt() ?: 0
        val p = totals?.optDouble("protein_g", 0.0)?.roundToInt() ?: 0
        val c = totals?.optDouble("carbs_g", 0.0)?.roundToInt() ?: 0
        val f = totals?.optDouble("fat_g", 0.0)?.roundToInt() ?: 0

        val left = tKcal - kcal
        val over = left < 0
        v.setTextViewText(R.id.kcal_left, nf.format(if (over) -left else left))
        v.setTextViewText(R.id.kcal_label, if (over) "kcal over" else "kcal left")
        val allowance = target?.optInt("allowance", 0) ?: 0
        v.setTextViewText(R.id.kcal_sub, "${nf.format(kcal)} of ${nf.format(tKcal)} kcal" +
            if (allowance > 0) "\nincl. +${nf.format(allowance)} for exercise" else "")
        v.setImageViewBitmap(R.id.ring, ring(context, if (tKcal > 0) kcal.toFloat() / tKcal else 0f, over))

        v.setTextViewText(R.id.protein_val, "$p / $tP g")
        v.setTextViewText(R.id.carbs_val, "$c / $tC g")
        v.setTextViewText(R.id.fat_val, "$f / $tF g")
        v.setProgressBar(R.id.protein_bar, 100, pct(p, tP), false)
        v.setProgressBar(R.id.carbs_bar, 100, pct(c, tC), false)
        v.setProgressBar(R.id.fat_bar, 100, pct(f, tF), false)

        v.setTextViewText(R.id.updated, statusLine(prefs, fresh))

        if (withItems) fillItems(context, v, data.takeIf { fresh })

        v.setOnClickPendingIntent(R.id.btn_add, PendingIntent.getActivity(
            context, 1, Intent(context, QuickAddActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        v.setOnClickPendingIntent(R.id.btn_refresh, PendingIntent.getBroadcast(
            context, 2, Intent(context, FoodWidget::class.java).setAction(FoodWidget.ACTION_REFRESH),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        v.setOnClickPendingIntent(R.id.widget_root, PendingIntent.getActivity(
            context, 3, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        return v
    }

    private fun fillItems(context: Context, v: RemoteViews, data: JSONObject?) {
        val rows = mutableListOf<Pair<String, String?>>() // name to kcal text; null kcal = pending
        val pending = data?.optJSONArray("pending") ?: JSONArray()
        for (i in 0 until pending.length()) rows += pending.getJSONObject(i).optString("text") to null
        val items = data?.optJSONArray("items") ?: JSONArray()
        for (i in 0 until items.length()) {
            val o = items.getJSONObject(i)
            rows += o.optString("food") to "${nf.format(o.optDouble("kcal", 0.0).roundToInt())} kcal"
        }
        v.setViewVisibility(R.id.empty_text, if (rows.isEmpty()) View.VISIBLE else View.GONE)
        for (i in ITEM_ROWS.indices) {
            val row = rows.getOrNull(i)
            if (row == null) {
                v.setViewVisibility(ITEM_ROWS[i], View.GONE)
                continue
            }
            v.setViewVisibility(ITEM_ROWS[i], View.VISIBLE)
            v.setTextViewText(ITEM_NAMES[i], row.first)
            if (row.second == null) {
                v.setTextViewText(ITEM_KCALS[i], "Pending")
                v.setTextColor(ITEM_KCALS[i], context.getColor(R.color.widget_pending))
            } else {
                v.setTextViewText(ITEM_KCALS[i], row.second)
                v.setTextColor(ITEM_KCALS[i], context.getColor(R.color.widget_subtext))
            }
        }
        val extra = rows.size - ITEM_ROWS.size
        v.setViewVisibility(R.id.more_text, if (extra > 0) View.VISIBLE else View.GONE)
        if (extra > 0) v.setTextViewText(R.id.more_text, "+$extra more")
    }

    private fun statusLine(prefs: Prefs, fresh: Boolean): String {
        val at = prefs.widgetUpdatedMillis
        val time = if (at > 0) DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at)) else null
        return when {
            !prefs.isConfigured -> "Open Health Sync to set up"
            prefs.widgetError.isNotBlank() && time != null -> "Offline · last updated $time"
            prefs.widgetError.isNotBlank() -> "Couldn't update"
            !fresh || time == null -> "Not updated yet today"
            else -> "Updated $time"
        }
    }

    private fun pct(value: Int, target: Int): Int = if (target <= 0) 0 else min(100, max(0, value * 100 / target))

    /** Draws the calorie ring: a track, then an arc for the share of the target eaten. */
    private fun ring(context: Context, fraction: Float, over: Boolean): Bitmap {
        val density = context.resources.displayMetrics.density
        val size = (88 * density).roundToInt()
        val stroke = 9 * density
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val box = RectF(stroke / 2, stroke / 2, size - stroke / 2, size - stroke / 2)
        val night = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = stroke
            color = if (night) 0xFF2D323B.toInt() else 0xFFE8EBF0.toInt()
        }
        canvas.drawArc(box, 0f, 360f, false, track)
        val sweep = min(fraction, 1f) * 360f
        if (sweep > 0f) {
            val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = stroke
                strokeCap = Paint.Cap.ROUND
                color = context.getColor(if (over) R.color.ring_over else R.color.ring_kcal)
            }
            canvas.drawArc(box, -90f, sweep, false, arc)
        }
        return bmp
    }
}
