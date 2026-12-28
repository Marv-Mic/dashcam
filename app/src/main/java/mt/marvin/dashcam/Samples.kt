package mt.marvin.dashcam

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Collects the sound and sensor records (no video) of recent parking clips, to work out what a real bump looks like. */
object Samples {
    private const val PARKED = 20
    private const val DRIVING = 2
    private const val MAX_BYTES = 20L * 1024 * 1024

    private const val NAME = "Mazda 2 parking sounds"

    /** Queues every sounds file still in Downloads for Google Drive. It goes on Wi-Fi and leaves the phone once Google has it. */
    fun send(c: Context) {
        if (!Drive.on(c)) return
        c.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME, MediaStore.Downloads.SIZE),
            "${MediaStore.Downloads.DISPLAY_NAME} LIKE ?", arrayOf("$NAME%.zip"), null)?.use { q ->
            while (q.moveToNext()) if (q.getLong(2) > 0)
                Drive.enqueue(c, android.content.ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, q.getLong(0)), q.getString(1), q.getLong(2))
        }
    }

    /** Writes a zip to Downloads and returns it with the number of clips in it. */
    fun collect(c: Context, progress: (String) -> Unit): Pair<Uri, Int> {
        progress("Reading the clip list…")
        val front = Cam.list().filter { it.lens == 'F' }.sortedByDescending { it.time }
        val clips = front.filter { it.parking && it.locked }.take(PARKED) + front.filter { !it.parking }.drop(1).take(DRIVING)
        if (clips.isEmpty()) throw IllegalStateException("No parking clips on the camera")
        val uri = c.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "$NAME ${java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HHmm"))}.zip")
            put(MediaStore.Downloads.MIME_TYPE, "application/zip")
        }) ?: throw java.io.IOException("Couldn't make a file in Downloads")
        var got = 0
        try {
            ZipOutputStream(c.contentResolver.openOutputStream(uri)!!).use { zip ->
                fun put(name: String, data: ByteArray) { zip.putNextEntry(ZipEntry(name)); zip.write(data); zip.closeEntry() }
                val info = JSONArray()
                var bytes = 0L
                for ((i, clip) in clips.withIndex()) {
                    if (bytes > MAX_BYTES && clip.parking) continue
                    progress("Clip ${i + 1} of ${clips.size}…")
                    val o = JSONObject().put("name", clip.name).put("size", clip.size).put("parking", clip.parking).put("locked", clip.locked)
                    info.put(o)
                    try {
                        val began = System.currentTimeMillis()
                        val moov = Sound.index(clip.path) ?: throw IllegalStateException("no index")
                        put("${clip.name}.moov", moov)
                        val t = Sound.track(moov)
                        if (t == null) o.put("problem", "no sound track") else {
                            val sound = Sound.read(clip.path, t) ?: throw IllegalStateException("sound stopped halfway")
                            put("${clip.name}.sound", sound)
                            bytes += sound.size
                            o.put("requests", t.chunks.size).put("timescale", t.timescale)
                        }
                        // The whole of each once-a-second record: besides the position it may hold the impact sensor.
                        val records = java.io.ByteArrayOutputStream()
                        for ((pos, size) in Gps.gpsTable(moov).orEmpty().take(70)) Gps.range(clip.path, pos, pos + minOf(size, 16384) - 1)?.let { records.write(it) }
                        put("${clip.name}.records", records.toByteArray())
                        o.put("ms", System.currentTimeMillis() - began)
                        got++
                    } catch (e: Exception) {
                        o.put("problem", "$e")
                        if (!Cam.connected) break // keep what we have
                    }
                }
                put("clips.json", info.toString(1).toByteArray())
            }
            if (got == 0) throw IllegalStateException("None of the clips could be read")
        } catch (e: Exception) {
            c.contentResolver.delete(uri, null, null)
            throw e
        }
        Log.add("Samples: $got of ${clips.size} clips collected")
        return uri to got
    }
}
