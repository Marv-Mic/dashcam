package mt.marvin.dashcam

import java.util.TreeMap
import kotlin.math.abs

/** Cuts the timeline into trips. */
internal object Drives {
    private const val LONG = 600L // standing still this long ends a trip
    private const val OFF = 180L  // the car's Bluetooth gone this long ends a trip too; a brief drop doesn't

    /** Times the car was switched off and on again, from its Bluetooth going (0) and coming back (1). */
    fun stops(events: List<Pair<Long, Int>>): List<LongRange> =
        events.sortedBy { it.first }.zipWithNext().filter { (a, b) -> a.second == 0 && b.second == 1 && b.first - a.first >= OFF }.map { (a, b) -> a.first..b.first }

    /**
     * Only movement counts: a parked car still sends positions, from its parking clips. What was logged while it
     * stood between two trips belongs to neither.
     */
    fun split(pts: List<Gps.Point>, stops: List<LongRange>): List<List<Gps.Point>> {
        val out = ArrayList<List<Gps.Point>>()
        val moving = pts.indices.filter { pts[it].kmh > 5 }
        if (moving.isEmpty()) return out
        var from = pts[moving.first()].epoch - 60
        fun cut(to: Long) { out += pts.filter { it.epoch in from..to } }
        for ((i, j) in moving.zipWithNext()) {
            val a = pts[i].epoch; val b = pts[j].epoch
            if (b - a <= 60) continue
            if (b - a > LONG || stops.any { it.first >= a - 30 && it.last <= b + 30 }) { cut(minOf(a + 60, (a + b) / 2)); from = maxOf(b - 60, (a + b) / 2 + 1) }
        }
        cut(pts[moving.last()].epoch + 60)
        return out
    }
}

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
            if (score(best) >= 3 && score(best) > score(0) && score(best) * 2 >= part.count { it.kmh > 10 }) part.map { Gps.Point(it.epoch + best, it.lat, it.lon, it.kmh) } else part
        }
        val byClip = index(fixed)
        return (fixed + live.filter { near(byClip, it.epoch, 15) == null }).sortedBy { it.epoch }.distinctBy { it.epoch }
    }

    private fun index(pts: List<Gps.Point>) = TreeMap<Long, Gps.Point>().apply { for (p in pts) put(p.epoch, p) }

    private fun near(m: TreeMap<Long, Gps.Point>, t: Long, s: Long) = listOfNotNull(m.floorEntry(t), m.ceilingEntry(t))
        .minByOrNull { abs(it.key - t) }?.takeIf { abs(it.key - t) <= s }?.value

    /** Unbroken stretches. Short breaks count, so an hour-out stretch isn't taken for part of the drive it landed next to. */
    private fun split(pts: List<Gps.Point>): List<List<Gps.Point>> {
        val out = ArrayList<ArrayList<Gps.Point>>()
        for (p in pts) {
            if (out.isEmpty() || p.epoch - out.last().last().epoch > 60) out += ArrayList<Gps.Point>()
            out.last() += p
        }
        return out
    }
}
