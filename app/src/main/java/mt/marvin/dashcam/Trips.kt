package mt.marvin.dashcam

import android.content.Context
import java.io.File

/**
 * Trip log: every time the app is connected it reads the GPS of front clips it hasn't seen yet and
 * keeps only the points (a few KB per drive). No video is stored.
 */
object Trips {
    class Trip(val points: List<Gps.Point>) {
        val start get() = points.first().epoch
        val end get() = points.last().epoch
        val km: Double get() = points.zipWithNext { a, b -> Gps.dist(a, b) }.filter { it < 2000 }.sum() / 1000
        val maxKmh get() = points.maxOf { it.kmh }
    }

    @Volatile var syncing = false
    @Volatile var progress = ""
    var onChange: (() -> Unit)? = null

    private fun file(c: Context) = File(c.filesDir, "trips.csv")
    private fun seen(c: Context) = c.getSharedPreferences("gps_seen3", Context.MODE_PRIVATE)

    /** Points for one clip, if logged. */
    fun forClip(c: Context, clip: Clip): List<Gps.Point> {
        val raw = seen(c).getString(clip.name, null) ?: return emptyList()
        if (raw.isEmpty()) return emptyList()
        val (a, b) = raw.split('-').map { it.toLong() }
        return all(c).filter { it.epoch in a..b }
    }

    @Synchronized fun all(c: Context): List<Gps.Point> {
        val f = file(c)
        if (!f.exists()) return emptyList()
        return f.readLines().mapNotNull { l ->
            val p = l.split(',')
            if (p.size < 4) null else try { Gps.Point(p[0].toLong(), p[1].toDouble(), p[2].toDouble(), p[3].toFloat()) } catch (_: Exception) { null }
        }.sortedBy { it.epoch }.distinctBy { it.epoch }
    }

    @Synchronized private fun append(c: Context, pts: List<Gps.Point>) {
        file(c).appendText(pts.joinToString("") { "${it.epoch},${"%.6f".format(java.util.Locale.US, it.lat)},${"%.6f".format(java.util.Locale.US, it.lon)},${"%.0f".format(java.util.Locale.US, it.kmh)}\n" })
    }

    /** Group points into drives: a gap of more than 10 minutes starts a new trip. */
    fun trips(c: Context): List<Trip> {
        val out = ArrayList<Trip>()
        var cur = ArrayList<Gps.Point>()
        for (p in all(c)) {
            if (cur.isNotEmpty() && p.epoch - cur.last().epoch > 600) { out += Trip(cur); cur = ArrayList() }
            cur += p
        }
        if (cur.isNotEmpty()) out += Trip(cur)
        return out.filter { it.points.size >= 3 && it.km >= 0.3 }.reversed()
    }

    /** Runs in the background after the clip list loads. Oldest clips first, as the camera overwrites those next. */
    fun sync(c: Context, clips: List<Clip>) {
        if (syncing) return
        val s = seen(c)
        // Newest first: the drive you just did shows up straight away; older ones fill in after.
        val todo = clips.filter { it.lens == 'F' && !s.contains(it.name) }.sortedByDescending { it.time }
            .drop(1) // the newest clip may still be recording
        if (todo.isEmpty()) return
        syncing = true
        Thread {
            try {
                for ((i, clip) in todo.withIndex()) {
                    if (!Cam.connected) break
                    while (SaveService.running || Thumbs.paused) Thread.sleep(1000) // saving and playing come first
                    progress = "Logging trips ${i + 1} of ${todo.size}"
                    onChange?.invoke()
                    val pts = try { Gps.read(clip.path, every = 5) } catch (e: Exception) { Log.add("GPS failed: $e"); null } ?: continue
                    if (pts.isNotEmpty()) { append(c, pts); Park.update(c, pts.last()) }
                    // A driving clip with no position yet (no GPS fix) gets another try next time; parked ones don't.
                    if (pts.isNotEmpty()) s.edit().putString(clip.name, "${pts.first().epoch}-${pts.last().epoch}").apply()
                    else if (clip.parking) s.edit().putString(clip.name, "").apply()
                }
            } finally {
                syncing = false
                progress = ""
                onChange?.invoke()
            }
        }.start()
    }

    fun sizeBytes(c: Context) = file(c).let { if (it.exists()) it.length() else 0L }
    /** Everything is kept; the home screen warns past this size. */
    const val WARN_BYTES = 1L shl 30
}
