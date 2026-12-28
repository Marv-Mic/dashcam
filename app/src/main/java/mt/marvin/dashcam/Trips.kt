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
        fun thinned() = org.json.JSONArray().also { out -> few().forEach { out.put(org.json.JSONArray().put(it.lat).put(it.lon)) } }

        /** Seconds from the start for each of those pairs. */
        fun times() = org.json.JSONArray().also { out -> few().forEach { out.put(it.epoch - start) } }

        private fun few(): List<Gps.Point> {
            val step = maxOf(1, points.size / 400)
            return points.filterIndexed { i, _ -> i % step == 0 || i == points.size - 1 }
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
        return Align.merge(load(file(c)), load(liveFile(c)))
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

    // ---- when the car's Bluetooth came (1) and went (0): the surest sign of where a trip starts and ends
    private fun btFile(c: Context) = File(c.filesDir, "bt.csv")

    @Synchronized fun addBluetooth(c: Context, on: Boolean) {
        importBluetooth(c)
        btFile(c).appendText("${System.currentTimeMillis() / 1000},${if (on) 1 else 0}\n")
    }

    /** The first time, takes what the camera log already has. */
    private fun importBluetooth(c: Context) {
        if (btFile(c).exists()) return
        btFile(c).writeText(try { Log.bluetooth(c).joinToString("") { "${it.first},${it.second}\n" } } catch (_: Exception) { "" })
    }

    @Synchronized private fun stops(c: Context): List<LongRange> {
        importBluetooth(c)
        return Drives.stops(btFile(c).readLines().mapNotNull { l -> val p = l.split(','); (p[0].toLongOrNull() ?: return@mapNotNull null) to (p.getOrNull(1)?.toIntOrNull() ?: return@mapNotNull null) })
    }

    /** Group points into drives: the car switched off, or no movement for more than 10 minutes, ends a trip. */
    fun trips(c: Context): List<Trip> {
        return Drives.split(all(c), stops(c)).map { Trip(it) }.filter { it.points.size >= 3 && it.km >= 0.3 }.reversed()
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
                    val pts = try { Gps.read(clip.path, every = 5, quiet = true) } catch (e: Exception) { Log.add("GPS failed: $e"); null }
                    if (pts == null) { if (Cam.stillThere(c)) continue else break }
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

    /** When each front clip started, going by its first position. */
    fun starts(c: Context): Map<String, Long> = seen(c).all.mapNotNull { (k, v) -> (v as? String)?.substringBefore('-')?.toLongOrNull()?.let { k to it } }.toMap()

    fun sizeBytes(c: Context) = file(c).length() + liveFile(c).length()
    /** Everything is kept; the home screen warns past this size. */
    const val WARN_BYTES = 1L shl 30
}
