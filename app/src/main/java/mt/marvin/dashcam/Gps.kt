package mt.marvin.dashcam

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Reads the GPS track that Viofo cameras store inside each front clip, without downloading the video.
 * The clip's index ("moov") sits in the first 64 KB and lists where each one-second GPS record lives;
 * we fetch just those few hundred bytes with HTTP range requests. Method from viofosync / Sergei Franco.
 */
object Gps {
    class Point(val epoch: Long, val lat: Double, val lon: Double, val kmh: Float)

    /** [every] = keep one point in N seconds (fewer requests; 3 s is plenty for a route line). */
    fun read(path: String, every: Int = 3, quiet: Boolean = false): List<Point>? {
        val head = range(path, 0, 65535) ?: return null // couldn't reach the camera: try again next time
        val table = gpsTable(head)
        if (table == null) { Log.add("GPS $path: no gps index in the first ${head.size} bytes (boxes: ${boxes(head)})"); return emptyList() }
        val out = ArrayList<Point>()
        var logged = false
        for ((i, e) in table.withIndex()) {
            if (i % every != 0 && i != table.size - 1) continue
            val (pos, size) = e
            if (size < 20) continue
            // Records are 16 KB boxes on the A329S but the position sits in the first ~100 bytes.
            val rec = range(path, pos, pos + minOf(size, 512) - 1) ?: continue
            val pt = parse(rec)
            if (pt != null) out += pt
            else if (!logged) { logged = true; Log.add("GPS $path: record at $pos ($size bytes) has no fix: ${rec.take(96).joinToString("") { "%02x".format(it) }}") }
        }
        if (!quiet) Log.add("GPS $path: ${table.size} records, ${out.size} positions kept")
        return filter(out)
    }

    /** Every position in a clip on the phone, one a second, with nothing filtered out. Empty when it has none. */
    fun local(f: java.io.File): List<Point> = java.io.RandomAccessFile(f, "r").use { r ->
        fun at(pos: Long, n: Int): ByteArray { r.seek(pos); val b = ByteArray(minOf(n.toLong(), maxOf(0, r.length() - pos)).toInt()); r.readFully(b); return b }
        val table = gpsTable(at(0, 65536)) ?: return emptyList()
        val out = table.filter { it.second >= 20 }.mapNotNull { (pos, size) -> try { parse(at(pos, minOf(size, 512))) } catch (_: Exception) { null } }
        if (out.size >= table.size * 9 / 10) out else emptyList()
    }

    fun boxes(b: ByteArray): String {
        val bb = ByteBuffer.wrap(b).order(ByteOrder.BIG_ENDIAN)
        val names = ArrayList<String>()
        var off = 0
        while (off + 8 <= b.size && names.size < 12) {
            val size = bb.getInt(off).toLong() and 0xffffffffL
            val type = String(b, off + 4, 4, Charsets.ISO_8859_1)
            names += "$type:$size"
            if (type == "moov") {
                var sub = off + 8
                while (sub + 8 <= minOf(b.size, (off + size).toInt()) && names.size < 24) {
                    val ss = bb.getInt(sub); names += "  " + String(b, sub + 4, 4, Charsets.ISO_8859_1) + ":$ss"
                    if (ss < 8) break; sub += ss
                }
            }
            if (size < 8) break
            off += size.toInt()
        }
        return names.joinToString(" ")
    }

    fun range(path: String, from: Long, to: Long): ByteArray? = try {
        Cam.lock.lock()
        try {
            val con = Cam.open(path, 8000)
            con.setRequestProperty("Range", "bytes=$from-$to")
            try {
                if (con.responseCode != 206 && from > 0) { Log.add("GPS: camera ignored range request (${con.responseCode})"); null }
                else con.inputStream.use { input ->
                    val want = (to - from + 1).toInt()
                    val buf = ByteArray(want); var n = 0
                    while (n < want) { val r = input.read(buf, n, want - n); if (r < 0) break; n += r }
                    buf.copyOf(n)
                }
            } finally { con.disconnect() }
        } finally { Cam.lock.unlock() }
    } catch (e: Exception) { Log.add("GPS read failed: ${e.message}"); null }

    /** Walk ftyp/…/moov and return the (offset, size) list from the "gps " box. */
    fun gpsTable(b: ByteArray): List<Pair<Long, Int>>? {
        val bb = ByteBuffer.wrap(b).order(ByteOrder.BIG_ENDIAN)
        var off = 0
        while (off + 8 <= b.size) {
            val size = bb.getInt(off).toLong() and 0xffffffffL
            val type = String(b, off + 4, 4, Charsets.ISO_8859_1)
            if (size < 8) return null
            if (type == "moov") {
                var sub = off + 8
                val end = minOf((off + size).toInt(), b.size)
                while (sub + 8 <= end) {
                    val ss = bb.getInt(sub)
                    val st = String(b, sub + 4, 4, Charsets.ISO_8859_1)
                    if (ss < 8) return null
                    if (st == "gps ") {
                        val list = ArrayList<Pair<Long, Int>>()
                        var p = sub + 16
                        val stop = minOf(sub + ss, b.size)
                        while (p + 8 <= stop) {
                            val pos = bb.getInt(p).toLong() and 0xffffffffL
                            val len = bb.getInt(p + 4)
                            if (pos > 0 && len > 0) list += pos to len
                            p += 8
                        }
                        return list
                    }
                    sub += ss
                }
                return null
            }
            off += size.toInt()
        }
        return null
    }

    /** One record: "free" box, "GPS " magic, then time, A/N/E flags, position, speed. */
    private fun parse(rec: ByteArray): Point? {
        if (rec.size < 24 || String(rec, 4, 4, Charsets.ISO_8859_1) != "free" || String(rec, 8, 4, Charsets.ISO_8859_1) != "GPS ") return null
        val d = rec.copyOfRange(12, rec.size)
        var p = d.size - 20
        var at = -1
        while (p > 24) { // newer cameras (A329S) put the data at a varying offset: find "A" + N/S + E/W
            val a = d[p].toInt().toChar(); val ns = d[p + 1].toInt().toChar(); val ew = d[p + 2].toInt().toChar()
            if (a == 'A' && (ns == 'N' || ns == 'S') && (ew == 'E' || ew == 'W')) { at = p - 24; break }
            p--
        }
        if (at < 0 || at + 44 > d.size) return null
        val bb = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
        val h = bb.getInt(at); val mi = bb.getInt(at + 4); val s = bb.getInt(at + 8)
        val y = bb.getInt(at + 12); val mo = bb.getInt(at + 16); val day = bb.getInt(at + 20)
        val ns = d[at + 25].toInt().toChar(); val ew = d[at + 26].toInt().toChar()
        val latRaw = bb.getFloat(at + 28); val lonRaw = bb.getFloat(at + 32)
        val knots = bb.getFloat(at + 36)
        val epoch = try {
            java.time.LocalDateTime.of(2000 + y, mo, day, h, mi, s).toEpochSecond(java.time.ZoneOffset.UTC)
        } catch (_: Exception) { return null }
        fun deg(v: Float, neg: Boolean): Double { val m = v % 100.0; val r = (v - m) / 100.0 + m / 60.0; return if (neg) -r else r }
        val lat = deg(latRaw, ns == 'S'); val lon = deg(lonRaw, ew == 'W')
        if (lat == 0.0 && lon == 0.0 || kotlin.math.abs(lat) > 90 || kotlin.math.abs(lon) > 180) return null
        return Point(epoch, lat, lon, knots * 1.852f)
    }

    /** Drop lone GPS spikes (a point far from both neighbours). */
    private fun filter(pts: List<Point>): List<Point> {
        if (pts.size < 3) return pts
        return pts.filterIndexed { i, p ->
            val a = pts.getOrNull(i - 1) ?: pts[i + 1]
            val b = pts.getOrNull(i + 1) ?: pts[i - 1]
            !(dist(p, a) > 2000 && dist(p, b) > 2000)
        }
    }

    fun dist(a: Point, b: Point): Double {
        val r = 6371000.0
        val dLat = Math.toRadians(b.lat - a.lat); val dLon = Math.toRadians(b.lon - a.lon)
        val h = Math.sin(dLat / 2).let { it * it } + Math.cos(Math.toRadians(a.lat)) * Math.cos(Math.toRadians(b.lat)) * Math.sin(dLon / 2).let { it * it }
        return 2 * r * Math.asin(Math.sqrt(h))
    }
}
