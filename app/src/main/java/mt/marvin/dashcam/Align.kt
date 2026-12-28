package mt.marvin.dashcam

import java.util.TreeMap
import kotlin.math.abs

/**
 * Puts the clips' positions and the ones logged live on one timeline. Live times come from the phone, so they are right.
 * Clip times come from the camera, whose clock can be whole hours out until it's fixed: a stretch of driving that
 * matches the live route some hours away is moved back to the true time.
 */
internal object Align {
    fun merge(clips: List<Gps.Point>, live: List<Gps.Point>): List<Gps.Point> {
        if (live.isEmpty()) return clips
        val byLive = index(live)
        val fixed = split(clips).flatMap { part ->
            // Only moving points count: a parked car is in the same place at every hour.
            fun score(h: Long) = part.count { p -> p.kmh > 10 && near(byLive, p.epoch + h, 5)?.let { it.kmh > 10 && Gps.dist(it, p) < 200 } == true }
            val best = listOf(-1L, 1L, -2L, 2L).map { it * 3600 }.maxByOrNull { score(it) }!!
            if (score(best) >= 3 && score(best) > score(0)) part.map { Gps.Point(it.epoch + best, it.lat, it.lon, it.kmh) } else part
        }
        val byClip = index(fixed)
        return (fixed + live.filter { near(byClip, it.epoch, 15) == null }).sortedBy { it.epoch }.distinctBy { it.epoch }
    }

    private fun index(pts: List<Gps.Point>) = TreeMap<Long, Gps.Point>().apply { for (p in pts) put(p.epoch, p) }

    private fun near(m: TreeMap<Long, Gps.Point>, t: Long, s: Long) = listOfNotNull(m.floorEntry(t), m.ceilingEntry(t))
        .minByOrNull { abs(it.key - t) }?.takeIf { abs(it.key - t) <= s }?.value

    private fun split(pts: List<Gps.Point>): List<List<Gps.Point>> {
        val out = ArrayList<ArrayList<Gps.Point>>()
        for (p in pts) {
            if (out.isEmpty() || p.epoch - out.last().last().epoch > 600) out += ArrayList<Gps.Point>()
            out.last() += p
        }
        return out
    }
}
