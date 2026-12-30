package mt.marvin.dashcam

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.provider.MediaStore
import java.time.ZoneId
import java.util.concurrent.LinkedBlockingDeque
import kotlin.concurrent.withLock

/**
 * Copies clips from the camera into the phone's gallery (Movies/Dashcam), one at a time.
 * Runs as a foreground service only while you're saving, so it keeps going if you switch apps.
 */
class SaveService : Service() {
    /** Android 15 and later allow 6 hours a day of this in the background; past that the service has to stop itself. */
    override fun onTimeout(startId: Int, type: Int) { stopSelf() }


    data class Progress(val clip: Clip?, val done: Int, val total: Int, val bytes: Long, val size: Long, val speed: Double)

    interface Listener {
        fun onProgress(p: Progress)
        fun onSaved(clip: Clip)
        fun onFinished(failed: List<String>, deleted: Int)
    }

    companion object {
        private val queue = LinkedBlockingDeque<Clip>()
        @Volatile var running = false
        @Volatile var listener: Listener? = null
        @Volatile var current: Progress? = null
        private var total = 0
        private var done = 0

        fun save(c: Context, clips: List<Clip>) {
            val fresh = clips.filter { cl -> !Saved.has(c, cl.name) && queue.none { it.name == cl.name } }
            if (fresh.isEmpty()) return
            synchronized(this) { if (!running) { total = 0; done = 0 }; total += fresh.size }
            queue.addAll(fresh)
            c.startForegroundService(Intent(c, SaveService::class.java))
        }

        /** Driving clips are kept: the original stays in the gallery and a small copy goes to the PC page. Others go to Drive whole. */
        fun keeps(c: Context, clip: Clip) = Drive.on(c) && !clip.parking && clip.lens in "FR"

        fun queued(name: String) = queue.any { it.name == name } || current?.clip?.name == name
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("save", "Saving clips", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, note("Saving clips…", 0, 0), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (!running) {
            running = true
            Thread { work() }.start()
        }
        return START_NOT_STICKY
    }

    private fun note(text: String, max: Int, now: Int): Notification =
        Notification.Builder(this, "save")
            .setSmallIcon(R.drawable.ic_launcher_fg)
            .setContentTitle(Car.NAME)
            .setContentText(text)
            .setOngoing(true)
            .apply { if (max > 0) setProgress(max, now, false) }
            .build()

    private fun work() {
        val failed = ArrayList<String>()
        var deleted = 0
        val deleteAfter = Cam.prefs(this).getBoolean("delete_after", false)
        val nm = getSystemService(NotificationManager::class.java)
        var lastNote = 0L
        while (true) {
            val first = queue.poll() ?: break
            var clip = first
            current = Progress(first, done, total, 0, first.size, 0.0)
            try {
                var name: String? = null
                if (keeps(this, first)) {
                    val now = finished(first)
                    clip = now.first
                    val names = TripClips.names(this, listOf(clip) + queue.filter { keeps(this, it) }, now.second)
                    KeepClips.request(this, names.values.toList())
                    name = names[clip.name]
                }
                val uri = copy(clip) { bytes, speed ->
                    val p = Progress(clip, done, total, bytes, clip.size, speed)
                    current = p
                    listener?.onProgress(p)
                    val now = System.currentTimeMillis()
                    if (now - lastNote > 1000) {
                        lastNote = now
                        val pct = if (clip.size > 0) (bytes * 100 / clip.size).toInt() else 0
                        nm.notify(1, note("Saving ${done + 1} of $total", 100, pct))
                    }
                }
                Saved.add(this, clip.name)
                if (name != null) {
                    KeepClips.done(this, name)
                    try { TripClips.adopt(this, clip, name, uri) } catch (e: Exception) { Log.add("Keep: no small copy of $name: $e") }
                } else if (Drive.on(this)) Drive.enqueue(this, uri, clip.name, clip.size)
                listener?.onSaved(clip)
                if (deleteAfter && Cam.delete(clip.path)) deleted++
            } catch (e: Exception) {
                failed += clip.name
            }
            done++
        }
        current = null
        running = false
        listener?.onFinished(failed, deleted)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Waits for the camera to finish this clip, if it's still recording it. Also returns the whole list. */
    private fun finished(clip: Clip): Pair<Clip, List<Clip>> {
        fun number(x: Clip) = x.name.substringBeforeLast('.').substringAfterLast('_').filter(Char::isDigit).toLongOrNull() ?: 0
        val until = System.currentTimeMillis() + 90_000
        while (true) {
            val all = Cam.list()
            val now = all.firstOrNull { it.name == clip.name } ?: throw IllegalStateException("not on the camera")
            if (all.any { it.lens == clip.lens && number(it) > number(clip) } || System.currentTimeMillis() > until) return now to all
            Thread.sleep(4_000)
        }
    }

    private fun copy(clip: Clip, progress: (Long, Double) -> Unit): android.net.Uri {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, clip.name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Dashcam")
            put(MediaStore.Video.Media.DATE_TAKEN, clip.time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: throw IllegalStateException("Gallery refused the file")
        var ok = false
        try {
            val here = TripClips.onPhone(this, clip)
            if (here != null) {
                val n = here.inputStream().use { i -> contentResolver.openOutputStream(uri)!!.use { o -> i.copyTo(o, 1 shl 20) } }
                if (n != clip.size) throw IllegalStateException("only $n of ${clip.size} bytes stored")
            } else Cam.lock.withLock {
                val (con, input) = Cam.stream(clip.path)
                try {
                    val expected = con.contentLengthLong
                    contentResolver.openOutputStream(uri)!!.use { out ->
                        val buf = ByteArray(256 * 1024)
                        var total = 0L
                        val start = System.nanoTime()
                        var last = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            total += n
                            val now = System.nanoTime()
                            if (now - last > 250_000_000) {
                                last = now
                                progress(total, total / ((now - start) / 1e9).coerceAtLeast(0.001))
                            }
                        }
                        if (expected > 0 && total < expected) throw IllegalStateException("Download cut short")
                    }
                } finally { input.close(); con.disconnect() }
            }
            contentResolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            ok = true
        } finally {
            if (!ok) contentResolver.delete(uri, null, null)
        }
        return uri
    }
}

/** Names of clips already in the gallery, so they show a tick. */
object Saved {
    private fun p(c: Context) = c.getSharedPreferences("saved", Context.MODE_PRIVATE)
    fun has(c: Context, name: String) = p(c).getBoolean(name, false)
    fun add(c: Context, name: String) = p(c).edit().putBoolean(name, true).apply()
}
