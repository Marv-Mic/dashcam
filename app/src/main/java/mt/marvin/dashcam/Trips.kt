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

    /** Trips stay on the phone this long; older ones are removed once they're in a backup. */
    const val KEEP_DAYS = 90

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
    fun backedUpTo(c: Context) = c.getSharedPreferences("trips", Context.MODE_PRIVATE).getLong("backedUpTo", 0)

    /**
     * Writes every logged drive to Downloads as a GPX file (opens in Google Earth, Google My Maps and most map apps)
     * and returns its address for sharing to Drive or Gmail. Afterwards trips older than [KEEP_DAYS] are removed.
     */
    fun backup(c: Context): android.net.Uri? {
        val pts = all(c)
        if (pts.isEmpty()) return null
        val iso = java.time.format.DateTimeFormatter.ISO_INSTANT
        val sb = StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gpx version=\"1.1\" creator=\"Mazda 2 app\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        var last = -1L
        for (p in pts) {
            if (last < 0 || p.epoch - last > 600) {
                if (last >= 0) sb.append("</trkseg></trk>\n")
                sb.append("<trk><name>").append(java.time.Instant.ofEpochSecond(p.epoch).atZone(java.time.ZoneId.systemDefault())
                    .format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy HH:mm"))).append("</name><trkseg>\n")
            }
            sb.append("<trkpt lat=\"").append("%.6f".format(java.util.Locale.US, p.lat)).append("\" lon=\"")
                .append("%.6f".format(java.util.Locale.US, p.lon)).append("\"><time>").append(iso.format(java.time.Instant.ofEpochSecond(p.epoch)))
                .append("</time></trkpt>\n")
            last = p.epoch
        }
        sb.append("</trkseg></trk>\n</gpx>\n")
        val name = "Mazda 2 trips " + java.time.LocalDate.now() + ".gpx"
        val v = android.content.ContentValues().apply {
            put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "application/gpx+xml")
            put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, "Download/Mazda 2")
        }
        val uri = c.contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: return null
        c.contentResolver.openOutputStream(uri)?.use { it.write(sb.toString().toByteArray()) } ?: return null
        c.getSharedPreferences("trips", Context.MODE_PRIVATE).edit().putLong("backedUpTo", pts.last().epoch).apply()
        prune(c)
        return uri
    }

    /** Removes points older than [KEEP_DAYS], but only ones already in a backup. */
    @Synchronized fun prune(c: Context) {
        val cut = minOf(System.currentTimeMillis() / 1000 - KEEP_DAYS * 86400L, backedUpTo(c))
        val pts = all(c)
        if (pts.none { it.epoch < cut }) return
        file(c).delete()
        append(c, pts.filter { it.epoch >= cut })
    }
}
