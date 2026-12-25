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

        /** The route as [lat, lon] pairs, at most ~400 of them, so maps stay quick. */
        fun thinned(): org.json.JSONArray {
            val step = maxOf(1, points.size / 400)
            val out = org.json.JSONArray()
            points.filterIndexed { i, _ -> i % step == 0 || i == points.size - 1 }.forEach { out.put(org.json.JSONArray().put(it.lat).put(it.lon)) }
            return out
        }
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

    /** Every position we have: the clips' own GPS, plus what was logged live for drives whose clips aren't read yet. */
    @Synchronized fun all(c: Context): List<Gps.Point> {
        val clips = load(file(c))
        val live = load(liveFile(c))
        if (live.isEmpty()) return clips
        return (clips + fillIn(clips, live)).sortedBy { it.epoch }.distinctBy { it.epoch }
    }

    /**
     * The live points that no clip covers. Clip times come from the camera and live ones from the phone, so if a
     * drive's route matches the clips a whole number of hours apart, the live points are moved onto the clips' time.
     */
    internal fun fillIn(clips: List<Gps.Point>, live: List<Gps.Point>): List<Gps.Point> {
        val byTime = java.util.TreeMap<Long, Gps.Point>()
        for (p in clips) byTime[p.epoch] = p
        fun near(t: Long, s: Long) = listOfNotNull(byTime.floorEntry(t), byTime.ceilingEntry(t))
            .minByOrNull { kotlin.math.abs(it.key - t) }?.takeIf { kotlin.math.abs(it.key - t) <= s }?.value
        val out = ArrayList<Gps.Point>()
        for (drive in split(live)) {
            val best = listOf(0L, 1L, -1L, 2L, -2L).map { it * 3600 }
                .maxByOrNull { h -> drive.count { p -> near(p.epoch + h, 5)?.let { Gps.dist(it, p) < 200 } == true } } ?: 0L
            for (p in drive) if (near(p.epoch + best, 15) == null) out += Gps.Point(p.epoch + best, p.lat, p.lon, p.kmh)
        }
        return out
    }

    private fun split(pts: List<Gps.Point>): List<List<Gps.Point>> {
        val out = ArrayList<List<Gps.Point>>()
        var cur = ArrayList<Gps.Point>()
        for (p in pts) {
            if (cur.isNotEmpty() && p.epoch - cur.last().epoch > 600) { out += cur; cur = ArrayList() }
            cur += p
        }
        if (cur.isNotEmpty()) out += cur
        return out
    }

    private fun liveFile(c: Context) = File(c.filesDir, "live.csv")

    /** One position logged while driving. */
    @Synchronized fun addLive(c: Context, p: Gps.Point) = write(liveFile(c), listOf(p))

    private fun load(f: File): List<Gps.Point> {
        if (!f.exists()) return emptyList()
        return f.readLines().mapNotNull { l ->
            val p = l.split(',')
            if (p.size < 4) null else try { Gps.Point(p[0].toLong(), p[1].toDouble(), p[2].toDouble(), p[3].toFloat()) } catch (_: Exception) { null }
        }.sortedBy { it.epoch }.distinctBy { it.epoch }
    }

    @Synchronized private fun append(c: Context, pts: List<Gps.Point>) = write(file(c), pts)

    private fun write(f: File, pts: List<Gps.Point>) {
        f.appendText(pts.joinToString("") { "${it.epoch},${"%.6f".format(java.util.Locale.US, it.lat)},${"%.6f".format(java.util.Locale.US, it.lon)},${"%.0f".format(java.util.Locale.US, it.kmh)}\n" })
    }

    /** Group points into drives: a gap of more than 10 minutes starts a new trip. */
    fun trips(c: Context): List<Trip> {
        return split(all(c)).map { Trip(it) }.filter { it.points.size >= 3 && it.km >= 0.3 }.reversed()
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
                var read = 0; var points = 0
                for ((i, clip) in todo.withIndex()) {
                    if (!Cam.connected) break
                    while (SaveService.running || Thumbs.paused) Thread.sleep(1000) // saving and playing come first
                    progress = "Logging trips ${i + 1} of ${todo.size}"
                    onChange?.invoke()
                    val pts = try { Gps.read(clip.path, every = 5, quiet = true) } catch (e: Exception) { Log.add("GPS failed: $e"); null } ?: continue
                    read++; points += pts.size
                    if (pts.isNotEmpty()) { append(c, pts); Park.update(c, pts.last()) }
                    // A driving clip with no position yet (no GPS fix) gets another try next time; parked ones don't.
                    if (pts.isNotEmpty()) s.edit().putString(clip.name, "${pts.first().epoch}-${pts.last().epoch}").apply()
                    else if (clip.parking) s.edit().putString(clip.name, "").apply()
                }
                if (points > 0) Backup.schedule(c)
                Log.add("Trips: read $read of ${todo.size} new clips, $points positions")
            } finally {
                syncing = false
                progress = ""
                onChange?.invoke()
            }
        }.start()
    }

    fun sizeBytes(c: Context) = file(c).length() + liveFile(c).length()
    /** Everything is kept; the home screen warns past this size. */
    const val WARN_BYTES = 1L shl 30
}
