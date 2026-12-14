package mt.marvin.dashcam

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.util.concurrent.LinkedBlockingDeque

/** Loads clip thumbnails one at a time (the camera dislikes parallel requests) and keeps them on disk. */
object Thumbs {
    private val mem = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val wanted = LinkedBlockingDeque<Pair<Clip, ImageView>>()
    private val failed = HashSet<String>()
    private val main = Handler(Looper.getMainLooper())
    private var worker: Thread? = null
    @Volatile var paused = false
    @Volatile private var cameraThumbs = true
    private lateinit var dir: File

    fun show(c: Context, clip: Clip?, view: ImageView) {
        view.tag = clip?.name
        view.setImageDrawable(null)
        clip ?: return
        mem.get(clip.name)?.let { view.setImageBitmap(it); return }
        dir = File(c.cacheDir, "thumbs").apply { mkdirs() }
        wanted.addFirst(clip to view) // newest request first: what's on screen now
        if (worker?.isAlive != true) worker = Thread { loop() }.apply { isDaemon = true; start() }
    }

    private fun loop() {
        while (true) {
            val (clip, view) = wanted.take()
            if (view.tag != clip.name) continue // scrolled away
            while (paused) Thread.sleep(300)
            val bmp = try { mem.get(clip.name) ?: load(clip) } catch (e: Throwable) { Log.add("Thumb failed: $e"); null } ?: continue
            mem.put(clip.name, bmp)
            main.post { if (view.tag == clip.name) view.setImageBitmap(bmp) }
        }
    }

    private fun load(clip: Clip): Bitmap? {
        val f = File(dir, clip.name + ".jpg")
        if (f.exists()) BitmapFactory.decodeFile(f.path)?.let { return it }
        if (clip.name in failed || !Cam.connected) return null
        val bytes = if (cameraThumbs) try { Cam.thumb(clip.path) } catch (_: Exception) { null } else null
        if (bytes != null) {
            f.writeBytes(bytes)
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }
        cameraThumbs = false // this camera doesn't hand out previews: make them from the video instead
        val bmp = Frame.grab(clip)
        if (bmp == null) { failed += clip.name; return null }
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        return bmp
    }
}
