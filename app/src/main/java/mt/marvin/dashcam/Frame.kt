package mt.marvin.dashcam

import android.graphics.Bitmap
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever

/**
 * Makes a thumbnail from the clip itself when the camera has no preview picture to give:
 * Android's decoder reads just the start of the file (index + first frame) through range requests.
 */
object Frame {
    private class RangeSource(val path: String, val total: Long) : MediaDataSource() {
        private val block = 256 * 1024
        private val cache = LinkedHashMap<Long, ByteArray>(16, 0.75f, true)
        var fetched = 0L

        private fun blockAt(i: Long): ByteArray {
            cache[i]?.let { return it }
            val from = i * block
            val to = minOf(from + block, total) - 1
            Cam.lock.lock()
            val data = try {
                val con = Cam.open(path, 10000)
                con.setRequestProperty("Range", "bytes=$from-$to")
                try {
                    con.inputStream.use { input ->
                        val want = (to - from + 1).toInt()
                        val buf = ByteArray(want); var n = 0
                        while (n < want) { val r = input.read(buf, n, want - n); if (r < 0) break; n += r }
                        if (n < want) buf.copyOf(n) else buf
                    }
                } finally { con.disconnect() }
            } finally { Cam.lock.unlock() }
            fetched += data.size
            if (fetched > 24L * 1024 * 1024) throw java.io.IOException("too much data for a thumbnail")
            cache[i] = data
            if (cache.size > 24) cache.remove(cache.keys.first())
            return data
        }

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position >= total) return -1
            val b = blockAt(position / block)
            val start = (position % block).toInt()
            if (start >= b.size) return -1
            val n = minOf(size, b.size - start)
            System.arraycopy(b, start, buffer, offset, n)
            return n
        }

        override fun getSize() = total
        override fun close() {}
    }

    /** Everything Android can tell about a clip from its header (for the test report). */
    fun meta(clip: Clip): String {
        val src = RangeSource(clip.path, clip.size)
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(src)
            val keys = mapOf(
                "duration ms" to MediaMetadataRetriever.METADATA_KEY_DURATION,
                "width" to MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH,
                "height" to MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT,
                "bitrate" to MediaMetadataRetriever.METADATA_KEY_BITRATE,
                "mime" to MediaMetadataRetriever.METADATA_KEY_MIMETYPE,
                "frames" to MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT,
                "fps" to MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE,
                "date" to MediaMetadataRetriever.METADATA_KEY_DATE,
                "location" to MediaMetadataRetriever.METADATA_KEY_LOCATION,
                "has audio" to MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO,
                "rotation" to MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION,
                "color" to MediaMetadataRetriever.METADATA_KEY_COLOR_STANDARD,
                "hdr transfer" to MediaMetadataRetriever.METADATA_KEY_COLOR_TRANSFER,
                "tracks" to MediaMetadataRetriever.METADATA_KEY_NUM_TRACKS,
            )
            keys.entries.joinToString(", ") { (k, v) -> "$k=${r.extractMetadata(v)}" } + " (read ${src.fetched shr 10} KB)"
        } catch (e: Exception) { "failed: ${e.message}" } finally { try { r.release() } catch (_: Exception) {} }
    }

    fun grab(clip: Clip): Bitmap? {
        val src = RangeSource(clip.path, clip.size)
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(src)
            r.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 480, 270)
                .also { Log.add("Frame thumbnail ${clip.name}: ${if (it != null) "ok" else "none"}, read ${src.fetched shr 10} KB") }
        } catch (e: Exception) {
            Log.add("Frame thumbnail ${clip.name} failed: ${e.message}")
            null
        } finally { try { r.release() } catch (_: Exception) {} }
    }
}
