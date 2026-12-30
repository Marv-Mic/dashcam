package mt.marvin.dashcam

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Parking clips for reviewing on the computer. At the car the newest clips, front and rear, are copied to the app's own space
 * (not the gallery). Later, on Wi-Fi, each is shrunk to 720p (about 15 MB instead of 170 MB, sound untouched)
 * and handed to the Drive upload. Nothing is removed from the camera.
 */
object PcClips {
    /** Moments per tap; each is a front and a rear clip. */
    const val BATCH = 20
    private const val JOB = 44
    private const val PIECE = 4L * 1024 * 1024
    private const val KEEP_FREE = 3L * 1024 * 1024 * 1024

    @Volatile var progress = ""
    @Volatile var stop = false

    private fun sent(c: Context) = c.getSharedPreferences("pcclips", Context.MODE_PRIVATE)
    private fun dir(c: Context) = File(c.filesDir, "pc").apply { mkdirs() }
    private fun small(c: Context) = File(c.filesDir, "pc-small").apply { mkdirs() }

    /** Clips copied from the camera and not yet shrunk. */
    fun copied(c: Context): List<File> = dir(c).listFiles { f -> f.name.endsWith(".MP4", true) }?.sortedBy { it.name } ?: emptyList()

    /** Copies the next batch, newest first. Returns how many made it and why it stopped early, if it did. */
    fun copy(c: Context): Pair<Int, String?> {
        progress = "Reading the clip list…"
        dir(c).listFiles { f -> f.name.endsWith(".part") }?.forEach { it.delete() }
        val done = sent(c)
        val (front, rear) = Cam.list().filter { it.parking && it.locked && it.lens in "FR" }.partition { it.lens == 'F' }
        // Front clips copied since the rear camera was added are stored as false, older ones as true: those stay front only.
        val todo = front.sortedByDescending { it.time }.mapNotNull { f ->
            val r = rear.firstOrNull { it.time == f.time }
            when {
                !done.contains(f.name) -> listOfNotNull(f, r?.takeIf { !done.contains(it.name) })
                r != null && !done.getBoolean(f.name, true) && !done.contains(r.name) -> listOf(r)
                else -> null
            }
        }.take(BATCH).flatten()
        if (todo.isEmpty()) return 0 to "No new parking clips on the camera"
        var n = 0
        for ((i, clip) in todo.withIndex()) {
            if (stop) return n to null
            if (dir(c).usableSpace - clip.size < KEEP_FREE) return n to "Your phone is nearly full"
            val part = File(dir(c), clip.name + ".part")
            part.outputStream().use { out ->
                var at = 0L
                while (at < clip.size) {
                    if (stop) { part.delete(); return n to null }
                    progress = "Copying clip ${i + 1} of ${todo.size}, ${at * 100 / clip.size}%"
                    // In pieces, so the position log and everything else still gets its turn with the camera.
                    val want = minOf(PIECE, clip.size - at)
                    val b = Gps.range(clip.path, at, at + want - 1) ?: Gps.range(clip.path, at, at + want - 1)
                    if (b == null || b.size < want) { part.delete(); return n to "Lost the camera" }
                    out.write(b)
                    at += b.size
                }
            }
            if (!part.renameTo(File(dir(c), clip.name))) { part.delete(); return n to "Couldn't store the clip" }
            done.edit().putBoolean(clip.name, false).apply()
            n++
        }
        return n to null
    }

    fun schedule(c: Context) {
        if (!Drive.on(c) || copied(c).isEmpty() && !TripClips.toShrink(c)) return
        c.getSystemService(JobScheduler::class.java).schedule(JobInfo.Builder(JOB, ComponentName(c, ShrinkJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
            .setPersisted(true)
            .build())
    }

    /** Shrinks what's been copied and queues it for Drive. */
    fun shrinkAll(c: Context, stopped: () -> Boolean) {
        for (f in copied(c)) {
            if (stopped()) return
            val out = File(small(c), f.name)
            out.delete()
            val began = System.currentTimeMillis()
            val problem = shrink(c, f, out, Size(MimeTypes.VIDEO_H264, 2_000_000), stopped) // plays in every browser
            if (stopped()) { out.delete(); return }
            if (problem == null && out.length() > 0) {
                Log.add("PC clips: ${f.name} ${f.length() shr 20} MB -> ${out.length() shr 20} MB in ${(System.currentTimeMillis() - began) / 1000} s")
                Drive.enqueue(c, Uri.fromFile(out), f.name, out.length())
            } else {
                Log.add("PC clips: couldn't shrink ${f.name}: $problem")
                out.delete()
                sent(c).edit().remove(f.name).apply() // still on the camera, so it can be copied again
            }
            f.delete()
        }
    }

    /** How to shrink: format, bits a second, frames a second (0 = as recorded), with or without sound, seconds between full frames. */
    internal class Size(val mime: String, val bits: Int, val fps: Int = 0, val sound: Boolean = true, val key: Float = 1f)

    /** Returns what went wrong, or null. */
    @OptIn(UnstableApi::class)
    internal fun shrink(c: Context, from: File, to: File, size: Size, stopped: () -> Boolean): String? {
        val thread = HandlerThread("shrink").apply { start() }
        val handler = android.os.Handler(thread.looper)
        val finished = CountDownLatch(1)
        var problem: String? = null
        var transformer: Transformer? = null
        handler.post {
            try {
                transformer = Transformer.Builder(c)
                    .setLooper(thread.looper)
                    .setVideoMimeType(size.mime)
                    .setEncoderFactory(DefaultEncoderFactory.Builder(c)
                        .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(size.bits).setiFrameIntervalSeconds(size.key).build()).build())
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) = finished.countDown()
                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            problem = "${exportException.errorCodeName} ${exportException.cause}"
                            finished.countDown()
                        }
                    })
                    .build()
                transformer!!.start(EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(from)))
                    .setRemoveAudio(!size.sound)
                    .setEffects(Effects(emptyList(), listOfNotNull(if (size.fps > 0) FrameDropEffect.createDefaultFrameDropEffect(size.fps.toFloat()) else null, Presentation.createForHeight(720)))).build(), to.path)
            } catch (e: Exception) { problem = "$e"; finished.countDown() }
        }
        val until = System.currentTimeMillis() + 5 * 60_000
        while (!finished.await(1, TimeUnit.SECONDS)) {
            if (!stopped() && System.currentTimeMillis() < until) continue
            problem = "stopped"
            val cancelled = CountDownLatch(1)
            handler.post { try { transformer?.cancel() } catch (_: Exception) {}; cancelled.countDown() }
            cancelled.await(5, TimeUnit.SECONDS)
            break
        }
        thread.quitSafely()
        return problem
    }
}

/** Copies in the background, so the screen can go off and you can drive while it works. */
class PcClipsService : Service() {
    /** Android 15 and later allow 6 hours a day of this in the background; past that the service has to stop itself. */
    override fun onTimeout(startId: Int, type: Int) { stopSelf() }

    companion object { @Volatile var running = false }

    override fun onBind(i: Intent?): IBinder? = null

    private fun note(text: String) = Notification.Builder(this, "save").setSmallIcon(R.drawable.ic_launcher_fg)
        .setContentTitle("Parking clips for your PC").setContentText(text).setOngoing(true).build()

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("save", "Saving clips", NotificationManager.IMPORTANCE_LOW))
        startForeground(5, note("Starting…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (running) return START_NOT_STICKY
        running = true
        PcClips.stop = false
        val awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mazda2:pcclips")
        awake.acquire(60 * 60_000L)
        Thread {
            val ticker = Thread { try { while (true) { Thread.sleep(1500); nm.notify(5, note(PcClips.progress)) } } catch (_: InterruptedException) {} }
            ticker.start()
            val (n, why) = try { PcClips.copy(applicationContext) } catch (e: Exception) { 0 to "$e" }
            ticker.interrupt()
            ticker.join()
            Log.add("PC clips: $n copied" + if (why != null) " ($why)" else "")
            PcClips.progress = ""
            running = false
            PcClips.schedule(applicationContext)
            Ui.toast(applicationContext, (if (n > 0) "$n clips copied. They upload once you're on Wi-Fi." else "No clips copied.") + if (why != null) " $why." else "")
            if (awake.isHeld) awake.release()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }.start()
        return START_NOT_STICKY
    }
}

/** Runs on Wi-Fi: shrinks the copied clips and passes them to the Drive upload. */
class ShrinkJob : JobService() {
    @Volatile private var stopped = false

    override fun onStartJob(params: JobParameters): Boolean {
        stopped = false
        // During a drive the phone has its hands full with copying. It's scheduled again when the drive ends.
        val halt = { stopped || CarSyncService.running }
        Thread {
            try { PcClips.shrinkAll(applicationContext, halt) } catch (e: Exception) { Log.add("PC clips: $e") }
            try { TripClips.shrinkAll(applicationContext, halt) } catch (e: Exception) { Log.add("Trip footage: $e") }
            if (!stopped) jobFinished(params, false)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopped = true
        return true
    }
}
