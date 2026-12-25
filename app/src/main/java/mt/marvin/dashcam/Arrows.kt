package mt.marvin.dashcam

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.atan2
import kotlin.math.cos

/** Direction arrows along a trip's line. */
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

    /** A thin chevron pointing up (north), small enough to sit inside the line. */
    fun chevron(size: Int, color: Int): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val s = size / 10f
        val path = Path().apply { moveTo(2.8f * s, 6.4f * s); lineTo(5 * s, 3.8f * s); lineTo(7.2f * s, 6.4f * s) }
        Canvas(bmp).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 1.3f * s; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
            this.color = color
        })
        return bmp
    }
}
