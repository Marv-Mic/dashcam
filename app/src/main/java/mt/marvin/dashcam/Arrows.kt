package mt.marvin.dashcam

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.atan2
import kotlin.math.cos

/** Direction arrows along a trip's line, and the A (start) and B (end) markers. */
object Arrows {
    /** [bearing] is in degrees clockwise from north. */
    class Arrow(val lat: Double, val lon: Double, val bearing: Float)

    /** An arrow every [spacing] metres along the route, pointing the way the car was going. */
    fun place(points: List<Gps.Point>, spacing: Double): List<Arrow> {
        // Points closer than 20 m are mostly GPS wobble (waiting at lights) and would point anywhere.
        val path = ArrayList<Gps.Point>()
        for (p in points) if (path.isEmpty() || Gps.dist(path.last(), p) >= 20) path += p
        val out = ArrayList<Arrow>()
        var next = spacing / 2
        var gone = 0.0
        for ((a, b) in path.zipWithNext()) {
            val len = Gps.dist(a, b)
            if (len > 2000) continue // a gap in the recording, not a road
            while (next <= gone + len) {
                val f = (next - gone) / len
                val east = (b.lon - a.lon) * cos(Math.toRadians(a.lat))
                out += Arrow(a.lat + (b.lat - a.lat) * f, a.lon + (b.lon - a.lon) * f,
                    Math.toDegrees(atan2(east, b.lat - a.lat)).toFloat())
                next += spacing
            }
            gone += len
        }
        return out
    }

    /** A chevron pointing up (north), outlined so it stands out on the line and on the map. */
    fun chevron(size: Int, fill: Int, outline: Int): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val s = size / 20f
        val path = Path().apply { moveTo(10 * s, 2 * s); lineTo(17 * s, 17 * s); lineTo(10 * s, 13 * s); lineTo(3 * s, 17 * s); close() }
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeJoin = Paint.Join.ROUND; strokeWidth = 3 * s }
        val g = Canvas(bmp)
        p.style = Paint.Style.STROKE; p.color = outline; g.drawPath(path, p)
        p.style = Paint.Style.FILL; p.color = fill; g.drawPath(path, p)
        return bmp
    }

    /** A round marker with a letter in it. */
    fun letter(size: Int, text: String, fill: Int, ink: Int): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val g = Canvas(bmp)
        val r = size / 2f
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = ink; g.drawCircle(r, r, r, p)
        p.color = fill; g.drawCircle(r, r, r * 0.86f, p)
        p.color = ink; p.textAlign = Paint.Align.CENTER; p.textSize = size * 0.55f; p.isFakeBoldText = true
        g.drawText(text, r, r - (p.ascent() + p.descent()) / 2, p)
        return bmp
    }
}
