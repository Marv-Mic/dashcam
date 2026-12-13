package mt.marvin.dashcam

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** Small helpers so the screens can be built in code with the system theme colours. */
object Ui {
    private val main = Handler(Looper.getMainLooper())

    fun toast(c: Context, text: String) = main.post { Toast.makeText(c.applicationContext, text, Toast.LENGTH_LONG).show() }

    fun dp(c: Context, v: Number): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), c.resources.displayMetrics).toInt()

    fun color(c: Context, id: Int) = c.getColor(id)

    fun round(c: Context, colorId: Int, radiusDp: Int = 20, strokeId: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            setColor(color(c, colorId))
            cornerRadius = dp(c, radiusDp).toFloat()
            if (strokeId != 0) setStroke(dp(c, 1), color(c, strokeId))
        }

    fun text(c: Context, s: String, sizeSp: Float = 15f, colorId: Int = R.color.fg, bold: Boolean = false) =
        TextView(c).apply {
            text = s
            textSize = sizeSp
            setTextColor(color(c, colorId))
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }

    fun label(c: Context, s: String) = text(c, s, 13f, R.color.muted, true).apply {
        setPadding(dp(c, 4), dp(c, 18), 0, dp(c, 8))
    }

    /** A pill button. primary = filled accent colour. */
    fun button(c: Context, s: String, primary: Boolean = false, onClick: (View) -> Unit) =
        TextView(c).apply {
            text = s
            gravity = Gravity.CENTER
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(color(c, if (primary) R.color.on_accent else R.color.fg))
            background = round(c, if (primary) R.color.accent else R.color.card, 28)
            setPadding(dp(c, 18), dp(c, 14), dp(c, 18), dp(c, 14))
            isClickable = true
            setOnClickListener(onClick)
        }

    /** A toggle chip; call setOn to restyle. */
    fun chip(c: Context, s: String, onClick: (TextView) -> Unit) = TextView(c).apply {
        text = s
        gravity = Gravity.CENTER
        textSize = 14f
        setPadding(dp(c, 16), dp(c, 9), dp(c, 16), dp(c, 9))
        setOnClickListener { onClick(this) }
        setOn(this, false)
    }

    fun setOn(t: TextView, on: Boolean) {
        val c = t.context
        t.isSelected = on
        t.setTextColor(color(c, if (on) R.color.chip_on_fg else R.color.fg))
        t.background = round(c, if (on) R.color.chip_on else R.color.card, 18)
    }

    fun row(c: Context) = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }

    fun lp(w: Int, h: Int, weight: Float = 0f, end: Int = 0) =
        LinearLayout.LayoutParams(w, h, weight).apply { marginEnd = end }
}
