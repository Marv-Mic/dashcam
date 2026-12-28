package mt.marvin.dashcam

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Reads just the sound out of a clip on the camera. The clip's index says where each bit of audio sits between the
 * video frames, so only those bytes are asked for: about 1 MB instead of the whole 150 MB or more.
 */
object Sound {
    /** [format] is the index's own description of the audio (its "stsd" box); [sizes] the length of each audio frame. */
    class Track(val format: ByteArray, val timescale: Int, val sizes: IntArray, val chunks: List<Pair<Long, Int>>)

    /** The clip's index ("moov" box), or null when it can't be read. */
    fun index(path: String): ByteArray? {
        var at = 0L
        repeat(8) {
            val h = Gps.range(path, at, at + 15) ?: return null
            if (h.size < 16) return null
            val bb = ByteBuffer.wrap(h).order(ByteOrder.BIG_ENDIAN)
            var size = bb.getInt(0).toLong() and 0xffffffffL
            if (size == 1L) size = bb.getLong(8)
            if (size < 8) return null
            if (String(h, 4, 4, Charsets.ISO_8859_1) == "moov") return if (size > 16L * 1024 * 1024) null else Gps.range(path, at, at + size - 1)
            at += size
        }
        return null
    }

    private class Box(val type: String, val from: Int, val to: Int)

    private fun boxes(b: ByteBuffer, from: Int, to: Int): List<Box> {
        val out = ArrayList<Box>()
        var p = from
        while (p + 8 <= to) {
            val size = b.getInt(p)
            if (size < 8 || p + size > to) break
            out += Box(String(b.array(), p + 4, 4, Charsets.ISO_8859_1), p + 8, p + size)
            p += size
        }
        return out
    }

    fun track(moov: ByteArray): Track? {
        val b = ByteBuffer.wrap(moov).order(ByteOrder.BIG_ENDIAN)
        fun Box.child(type: String) = boxes(b, from, to).firstOrNull { it.type == type }
        for (trak in boxes(b, 8, moov.size).filter { it.type == "trak" }) {
            val mdia = trak.child("mdia") ?: continue
            val hdlr = mdia.child("hdlr") ?: continue
            if (String(moov, hdlr.from + 8, 4, Charsets.ISO_8859_1) != "soun") continue
            val mdhd = mdia.child("mdhd") ?: continue
            val timescale = b.getInt(mdhd.from + if (moov[mdhd.from].toInt() == 1) 20 else 12)
            val stbl = mdia.child("minf")?.child("stbl") ?: continue
            val stsd = stbl.child("stsd") ?: continue
            val stsz = stbl.child("stsz") ?: continue
            val stsc = stbl.child("stsc") ?: continue
            val wide = stbl.child("co64")
            val co = wide ?: stbl.child("stco") ?: continue
            val fixed = b.getInt(stsz.from + 4)
            val n = b.getInt(stsz.from + 8)
            val sizes = IntArray(n) { if (fixed != 0) fixed else b.getInt(stsz.from + 12 + it * 4) }
            // stsc: from which chunk on, how many frames each chunk holds.
            val runs = List(b.getInt(stsc.from + 4)) { b.getInt(stsc.from + 8 + it * 12) to b.getInt(stsc.from + 12 + it * 12) }
            val chunks = ArrayList<Pair<Long, Int>>()
            var frame = 0; var run = 0
            for (i in 0 until b.getInt(co.from + 4)) {
                while (run + 1 < runs.size && i + 1 >= runs[run + 1].first) run++
                var len = 0
                repeat(runs[run].second) { if (frame < n) len += sizes[frame++] }
                val pos = if (wide != null) b.getLong(co.from + 8 + i * 8) else b.getInt(co.from + 8 + i * 4).toLong() and 0xffffffffL
                if (len > 0) chunks += pos to len
            }
            return Track(moov.copyOfRange(stsd.from, stsd.to), timescale, sizes, chunks)
        }
        return null
    }

    /** The audio frames one after another, as the camera encoded them. */
    fun read(path: String, t: Track): ByteArray? {
        val out = ByteArrayOutputStream()
        var i = 0
        while (i < t.chunks.size) {
            // Neighbouring chunks go in one request.
            val from = t.chunks[i].first
            var len = t.chunks[i].second
            while (++i < t.chunks.size && t.chunks[i].first == from + len) len += t.chunks[i].second
            val part = Gps.range(path, from, from + len - 1) ?: return null
            if (part.size < len) return null
            out.write(part)
        }
        return out.toByteArray()
    }
}
