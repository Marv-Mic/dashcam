package mt.marvin.dashcam

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.Bundle
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.ceil
import kotlin.math.floor

/** The car battery: latest voltage, the last drive as a line, and the last 30 days as a low-to-high bar per day. */
class BatteryActivity : Activity() {
    private fun dp(v: Number) = Ui.dp(this, v)

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        val c = this
        val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(24), dp(20), dp(32)) }
        setContentView(ScrollView(c).apply { addView(col) })
        col.addView(Ui.text(c, "Car battery", 26f, bold = true))
        val all = Battery.all(c)
        val now = all.lastOrNull()
        val top = card()
        if (now == null) {
            top.addView(Ui.text(c, "No readings yet. The app logs the voltage once a minute while it's connected to the dashcam.", 15f))
            col.addView(top, gap(16))
            return
        }
        val zone = ZoneId.systemDefault()
        top.addView(Ui.text(c, "%.1f V".format(now.volts), 34f, bold = true))
        top.addView(Ui.text(c, Battery.meaning(now.volts), 15f, if (now.volts < 12f || now.volts > 15.2f) R.color.lock else R.color.fg))
        top.addView(Ui.text(c, Instant.ofEpochSecond(now.epoch).atZone(zone).format(DateTimeFormatter.ofPattern("EEE d MMM, HH:mm")), 13f, R.color.muted).apply { setPadding(0, dp(4), 0, 0) })
        col.addView(top, gap(16))

        val chart = VoltChart(c)
        val summary = Ui.text(c, "", 14f, R.color.muted).apply { setPadding(0, dp(10), 0, 0) }
        val drive = Ui.chip(c, "Last drive") {}
        val month = Ui.chip(c, "30 days") {}
        fun show(days: Boolean) {
            Ui.setOn(drive, !days); Ui.setOn(month, days)
            val shown = if (days) all.filter { it.epoch >= now.epoch - 30 * 86400L } else Battery.lastDrive(all)
            chart.show(shown, days)
            summary.text = "Lowest %.1f V · highest %.1f V".format(shown.minOf { it.volts }, shown.maxOf { it.volts })
        }
        drive.setOnClickListener { show(false) }
        month.setOnClickListener { show(true) }
        val chips = Ui.row(c)
        listOf<TextView>(drive, month).forEach { chips.addView(it, Ui.lp(0, WRAP_CONTENT, 1f, dp(8))) }
        col.addView(chips, gap(16))
        val box = card()
        box.addView(chart, Ui.lp(MATCH_PARENT, dp(220)))
        box.addView(summary)
        col.addView(box, gap(10))
        show(false)

        val help = card()
        help.addView(Ui.text(c, "With the engine running, about 13 to 15 V is normal. With it off, a healthy battery sits around 12.4 to 12.8 V.", 14f, R.color.muted))
        help.addView(Ui.text(c, "Readings come from the dashcam's power cable, so they only exist while the app is connected. The dashcam measures volts, not current, so it can't tell how much charge a trip put back. Right after a drive the voltage also reads a little high.", 14f, R.color.muted).apply { setPadding(0, dp(8), 0, 0) })
        col.addView(help, gap(10))
    }

    private fun gap(top: Int) = Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(top) }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = Ui.round(this@BatteryActivity, R.color.card, 22)
        setPadding(dp(18), dp(16), dp(18), dp(16))
    }
}

/** One series, so no legend: a line over the drive, or a bar per day from its lowest to its highest reading. */
class VoltChart(c: Context) : View(c) {
    private var data: List<Battery.Reading> = emptyList()
    private var days = false
    private val zone = ZoneId.systemDefault()
    private fun dp(v: Number) = Ui.dp(context, v).toFloat()
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = c.getColor(R.color.accent); strokeWidth = dp(2); strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val grid = Paint().apply { color = c.getColor(R.color.muted); alpha = 50; strokeWidth = dp(1) }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c.getColor(R.color.muted); textSize = 12 * resources.displayMetrics.scaledDensity }

    fun show(d: List<Battery.Reading>, perDay: Boolean) {
        data = d; days = perDay
        contentDescription = "Battery voltage, from %.1f to %.1f volts".format(d.minOf { it.volts }, d.maxOf { it.volts })
        invalidate()
    }

    override fun onDraw(g: Canvas) {
        if (data.isEmpty()) return
        // At least 12 to 15 V, so small wobbles don't look dramatic; wider when the readings are.
        val lo = minOf(12f, floor(data.minOf { it.volts })); val hi = maxOf(15f, ceil(data.maxOf { it.volts }))
        val left = dp(34); val right = width - dp(8); val top = dp(10); val bottom = height - dp(26)
        fun y(v: Float) = bottom - (v - lo) / (hi - lo) * (bottom - top)
        label.textAlign = Paint.Align.LEFT
        for (v in lo.toInt()..hi.toInt()) {
            g.drawLine(left, y(v.toFloat()), right, y(v.toFloat()), grid)
            g.drawText("$v V", 0f, y(v.toFloat()) + label.textSize / 3, label)
        }
        if (days) drawDays(g, left, right, ::y) else drawDrive(g, left, right, ::y)
    }

    private fun ends(g: Canvas, left: Float, right: Float, a: String, b: String) {
        label.textAlign = Paint.Align.LEFT; g.drawText(a, left, height - dp(6), label)
        label.textAlign = Paint.Align.RIGHT; if (b != a) g.drawText(b, right, height - dp(6), label)
    }

    private fun drawDrive(g: Canvas, left: Float, right: Float, y: (Float) -> Float) {
        val t0 = data.first().epoch; val t1 = data.last().epoch
        fun x(t: Long) = if (t1 == t0) right else left + (right - left) * (t - t0) / (t1 - t0)
        val path = Path()
        data.forEachIndexed { i, r -> if (i == 0) path.moveTo(x(r.epoch), y(r.volts)) else path.lineTo(x(r.epoch), y(r.volts)) }
        mark.style = Paint.Style.STROKE; mark.strokeWidth = dp(2); g.drawPath(path, mark)
        mark.style = Paint.Style.FILL; g.drawCircle(x(t1), y(data.last().volts), dp(4), mark)
        val f = DateTimeFormatter.ofPattern("HH:mm")
        fun time(t: Long) = Instant.ofEpochSecond(t).atZone(zone).format(f)
        ends(g, left, right, time(t0), time(t1))
    }

    private fun drawDays(g: Canvas, left: Float, right: Float, y: (Float) -> Float) {
        val end = Instant.ofEpochSecond(data.last().epoch).atZone(zone).toLocalDate()
        val start: LocalDate = end.minusDays(29)
        val step = (right - left) / 30
        mark.style = Paint.Style.STROKE; mark.strokeWidth = minOf(step * 0.6f, dp(8))
        for ((day, r) in data.groupBy { Instant.ofEpochSecond(it.epoch).atZone(zone).toLocalDate() }) {
            val i = day.toEpochDay() - start.toEpochDay()
            if (i < 0) continue
            val x = left + step * (i + 0.5f)
            g.drawLine(x, y(r.minOf { it.volts }), x, y(r.maxOf { it.volts }) - 0.5f, mark)
        }
        val f = DateTimeFormatter.ofPattern("d MMM")
        ends(g, left, right, start.format(f), end.format(f))
    }
}
