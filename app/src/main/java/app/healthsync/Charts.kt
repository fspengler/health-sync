package app.healthsync

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import kotlin.math.max
import kotlin.math.min

private fun Context.dp(v: Float) = v * resources.displayMetrics.density

/** Calorie ring with a big number and a small label in the middle. */
class RingView(context: Context) : View(context) {
    var fraction = 0f
    var arcColor = context.getColor(R.color.ring_kcal)
    var big = ""
    var small = ""

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = context.getColor(R.color.widget_track); strokeWidth = context.dp(12f)
    }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeWidth = context.dp(12f)
    }
    private val bigText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.widget_text); textSize = context.dp(26f); textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val smallText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.widget_subtext); textSize = context.dp(12f); textAlign = Paint.Align.CENTER
    }
    private val box = RectF()

    override fun onDraw(canvas: Canvas) {
        val s = min(width, height).toFloat()
        val inset = track.strokeWidth / 2
        val left = (width - s) / 2 + inset
        val top = (height - s) / 2 + inset
        box.set(left, top, left + s - 2 * inset, top + s - 2 * inset)
        canvas.drawArc(box, 0f, 360f, false, track)
        arc.color = arcColor
        val sweep = min(max(fraction, 0f), 1f) * 360f
        if (sweep > 0f) canvas.drawArc(box, -90f, sweep, false, arc)
        val cy = height / 2f
        canvas.drawText(big, width / 2f, cy + bigText.textSize * 0.25f, bigText)
        canvas.drawText(small, width / 2f, cy + bigText.textSize * 0.25f + smallText.textSize * 1.4f, smallText)
    }
}

/** One bar per day. A bar can have stacked segments; an optional per-day target shows as a tick. */
class BarChartView(context: Context) : View(context) {
    class Bar(val label: String, val segments: List<Pair<Float, Int>>, val target: Float? = null)

    var bars: List<Bar> = emptyList()
        set(v) { field = v; invalidate() }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.widget_subtext); textSize = context.dp(10f); textAlign = Paint.Align.CENTER
    }
    private val gridPaint = Paint().apply { color = context.getColor(R.color.widget_divider); strokeWidth = context.dp(1f) }
    private val targetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.widget_text); strokeWidth = context.dp(2f); strokeCap = Paint.Cap.ROUND
    }
    private val segPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        if (bars.isEmpty()) return
        val labelH = context.dp(16f)
        val chartH = height - labelH
        val maxV = max(1f, bars.maxOf { b -> max(b.segments.sumOf { it.first.toDouble() }.toFloat(), b.target ?: 0f) }) * 1.08f
        canvas.drawLine(0f, chartH, width.toFloat(), chartH, gridPaint)
        canvas.drawLine(0f, chartH / 2, width.toFloat(), chartH / 2, gridPaint)
        val slot = width.toFloat() / bars.size
        val barW = min(slot * 0.62f, context.dp(22f))
        val radius = min(barW / 2, context.dp(4f))
        val every = if (bars.size > 16) 3 else if (bars.size > 9) 2 else 1
        bars.forEachIndexed { i, b ->
            val cx = slot * i + slot / 2
            var y = chartH
            b.segments.forEach { (v, color) ->
                if (v <= 0f) return@forEach
                val h = v / maxV * chartH
                segPaint.color = color
                rect.set(cx - barW / 2, y - h, cx + barW / 2, y)
                canvas.drawRoundRect(rect, radius, radius, segPaint)
                y -= h
            }
            b.target?.let {
                val ty = chartH - it / maxV * chartH
                canvas.drawLine(cx - barW / 2 - context.dp(2f), ty, cx + barW / 2 + context.dp(2f), ty, targetPaint)
            }
            if (i % every == 0 || i == bars.lastIndex) canvas.drawText(b.label, cx, height - context.dp(3f), labelPaint)
        }
    }
}

/** A simple line with dots, scaled to its own range. */
class LineChartView(context: Context) : View(context) {
    var points: List<Float> = emptyList()
        set(v) { field = v; invalidate() }
    var lineColor = context.getColor(R.color.ring_kcal)
    var firstLabel = ""
    var lastLabel = ""

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = context.dp(2.5f); strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.widget_subtext); textSize = context.dp(10f)
    }
    private val gridPaint = Paint().apply { color = context.getColor(R.color.widget_divider); strokeWidth = context.dp(1f) }

    override fun onDraw(canvas: Canvas) {
        if (points.isEmpty()) return
        val labelH = context.dp(16f)
        val pad = context.dp(6f)
        val chartH = height - labelH - 2 * pad
        val lo = points.min()
        val hi = points.max()
        val span = if (hi - lo < 0.5f) 1f else hi - lo
        canvas.drawLine(0f, pad + chartH, width.toFloat(), pad + chartH, gridPaint)
        val step = if (points.size > 1) (width - 2 * pad) / (points.size - 1) else 0f
        fun x(i: Int) = pad + step * i
        fun y(v: Float) = pad + chartH - (v - lo) / span * chartH
        line.color = lineColor
        dot.color = lineColor
        val path = Path()
        points.forEachIndexed { i, v -> if (i == 0) path.moveTo(x(i), y(v)) else path.lineTo(x(i), y(v)) }
        canvas.drawPath(path, line)
        if (points.size <= 40) points.forEachIndexed { i, v -> canvas.drawCircle(x(i), y(v), context.dp(2.5f), dot) }
        canvas.drawCircle(x(points.lastIndex), y(points.last()), context.dp(4f), dot)
        labelPaint.textAlign = Paint.Align.LEFT
        canvas.drawText(firstLabel, pad, height - context.dp(3f), labelPaint)
        labelPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText(lastLabel, width - pad, height - context.dp(3f), labelPaint)
    }
}
