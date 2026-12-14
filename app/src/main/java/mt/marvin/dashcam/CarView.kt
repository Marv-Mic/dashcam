package mt.marvin.dashcam

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View

/**
 * A flat top-down drawing of the car (nose to the right), in the theme's accent colour.
 * Cheap to draw: a handful of shapes, no images. Stand-in until the real 3D model arrives.
 */
class CarView(c: Context) : View(c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val body = c.getColor(R.color.accent)
    private val path = Path()
    private val r = RectF()

    override fun onDraw(cv: Canvas) {
        // Design box is 300 x 140 units, centred and scaled to fit.
        val s = minOf(width / 300f, height / 140f)
        cv.save()
        cv.translate((width - 300 * s) / 2, (height - 140 * s) / 2)
        cv.scale(s, s)

        p.color = 0x33000000
        cv.drawOval(RectF(14f, 22f, 290f, 134f), p)

        p.color = 0xFF151515.toInt()
        for (x in floatArrayOf(52f, 206f)) {
            r.set(x, 4f, x + 50f, 22f); cv.drawRoundRect(r, 6f, 6f, p)
            r.set(x, 118f, x + 50f, 136f); cv.drawRoundRect(r, 6f, 6f, p)
        }

        p.color = body
        r.set(10f, 12f, 292f, 128f)
        path.reset()
        path.addRoundRect(r, floatArrayOf(34f, 34f, 52f, 52f, 52f, 52f, 34f, 34f), Path.Direction.CW)
        cv.drawPath(path, p)
        // mirrors
        r.set(176f, 4f, 188f, 14f); cv.drawRoundRect(r, 4f, 4f, p)
        r.set(176f, 126f, 188f, 136f); cv.drawRoundRect(r, 4f, 4f, p)

        // roof, a shade darker
        p.color = shade(body, 0.82f)
        r.set(96f, 26f, 180f, 114f); cv.drawRoundRect(r, 14f, 14f, p)

        // glass
        p.color = 0xFF26323B.toInt()
        path.reset() // windscreen
        path.moveTo(180f, 26f); path.quadTo(200f, 22f, 214f, 18f)
        path.quadTo(224f, 70f, 214f, 122f); path.quadTo(200f, 118f, 180f, 114f); path.close()
        cv.drawPath(path, p)
        path.reset() // rear window
        path.moveTo(96f, 28f); path.quadTo(84f, 24f, 72f, 22f)
        path.quadTo(66f, 70f, 72f, 118f); path.quadTo(84f, 116f, 96f, 112f); path.close()
        cv.drawPath(path, p)
        p.color = 0x40FFFFFF // a glint on the windscreen
        path.reset(); path.moveTo(190f, 30f); path.lineTo(204f, 26f); path.lineTo(208f, 56f); path.lineTo(194f, 58f); path.close()
        cv.drawPath(path, p)

        // lights
        p.color = 0xFFFFF4DC.toInt()
        r.set(276f, 22f, 288f, 40f); cv.drawRoundRect(r, 5f, 5f, p)
        r.set(276f, 100f, 288f, 118f); cv.drawRoundRect(r, 5f, 5f, p)
        p.color = 0xFFD8402E.toInt()
        r.set(12f, 24f, 20f, 44f); cv.drawRoundRect(r, 4f, 4f, p)
        r.set(12f, 96f, 20f, 116f); cv.drawRoundRect(r, 4f, 4f, p)
        cv.restore()
    }

    private fun shade(c: Int, f: Float) =
        Color.rgb((Color.red(c) * f).toInt(), (Color.green(c) * f).toInt(), (Color.blue(c) * f).toInt())
}
