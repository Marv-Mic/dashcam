package mt.marvin.dashcam

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.Network
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Saved clips wait on the phone until it's on Wi-Fi with working internet (never mobile data, never the
 * camera's Wi-Fi), then upload to Google Drive › Mazda 2 app › Dashcam clips through the owner's own Apps Script
 * (script/Code.gs). A clip is removed from the phone only after Google confirms the whole file.
 * Uploads are resumable, so an interrupted one carries on where it stopped.
 */
object Drive {
    private const val JOB = 42
    private const val CHUNK = 8 * 1024 * 1024 // a multiple of 256 KB, as Google requires

    private fun p(c: Context) = c.getSharedPreferences("drive", Context.MODE_PRIVATE)

    var Context.driveUrl: String
        get() = p(this).getString("url", "") ?: ""
        set(v) = p(this).edit().putString("url", v.trim()).apply()

    fun on(c: Context) = c.driveUrl.startsWith("https://script.google.com/")

    class Item(val uri: String, val name: String, val size: Long, var session: String?) {
        fun json() = JSONObject().put("uri", uri).put("name", name).put("size", size).put("session", session ?: "")
    }

    @Synchronized fun items(c: Context): MutableList<Item> {
        val a = JSONArray(p(c).getString("queue", "[]"))
        return MutableList(a.length()) { i ->
            val o = a.getJSONObject(i)
            Item(o.getString("uri"), o.getString("name"), o.getLong("size"), o.optString("session").ifEmpty { null })
        }
    }

    @Synchronized private fun store(c: Context, list: List<Item>) =
        p(c).edit().putString("queue", JSONArray().apply { list.forEach { put(it.json()) } }.toString()).apply()

    @Synchronized fun enqueue(c: Context, uri: Uri, name: String, size: Long) {
        val list = items(c)
        if (list.none { it.name == name }) { list += Item(uri.toString(), name, size, null); store(c, list) }
        schedule(c)
    }

    @Synchronized private fun update(c: Context, item: Item, remove: Boolean) {
        val list = items(c).filterNot { it.name == item.name }.toMutableList()
        if (!remove) list += item
        store(c, list.sortedBy { it.name })
    }

    /** Free space in the Google account at the last upload, -1 when not known. */
    fun lastFree(c: Context) = p(c).getLong("free", -1)
    fun waiting(c: Context) = items(c).size

    /** Runs when Android sees unmetered internet. Persisted, so it survives a reboot. */
    fun schedule(c: Context) {
        if (items(c).isEmpty() || UploadJob.busy) return // a running upload picks up new clips by itself
        val js = c.getSystemService(JobScheduler::class.java)
        js.schedule(JobInfo.Builder(JOB, ComponentName(c, UploadJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
            .setPersisted(true)
            .setBackoffCriteria(60_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            .build())
    }

    // ------------------------------------------------------------------ upload

    /** Returns the number of clips finished, or throws. stop() is checked between chunks. */
    fun run(c: Context, net: Network, stop: () -> Boolean): Int = synchronized(uploading) { runLocked(c, net, stop) }

    // Adding a clip while one uploads makes Android restart the job. The new run waits here for the
    // old one to let go, then reads the queue afresh, so the same clip is never sent twice.
    private val uploading = Any()

    private fun runLocked(c: Context, net: Network, stop: () -> Boolean): Int {
        var finished = 0
        val seen = HashSet<String>()
        while (!stop()) {
            val item = items(c).firstOrNull { seen.add(it.name) } ?: break
            val uri = Uri.parse(item.uri)
            val exists = try { c.contentResolver.openFileDescriptor(uri, "r")?.close(); true } catch (_: Exception) { false }
            if (!exists) { Log.add("Drive: ${item.name} no longer on the phone, skipped"); update(c, item, remove = true); continue }
            if (upload(c, net, item, uri, stop)) {
                // It's in Drive now: a file that can't be deleted must not send it again.
                try { if (uri.scheme == "file") java.io.File(uri.path!!).delete() else Folder.delete(c, uri) } catch (e: Exception) { Log.add("Drive: couldn't remove ${item.name} from the phone: $e") }
                update(c, item, remove = true)
                finished++
                Log.add("Drive: ${item.name} uploaded and removed from the phone")
            }
        }
        return finished
    }

    private fun upload(c: Context, net: Network, item: Item, uri: Uri, stop: () -> Boolean): Boolean {
        repeat(2) { attempt ->
            val session = item.session ?: start(c, net, item).also { item.session = it; update(c, item, remove = false) }
            var offset = when (val r = status(net, session, item.size)) {
                -1L -> return true          // Google already has the whole file
                -2L -> { item.session = null; update(c, item, remove = false); if (attempt == 0) return@repeat else throw IllegalStateException("Upload session expired") }
                else -> r
            }
            c.contentResolver.openInputStream(uri)!!.use { input ->
                var skipped = 0L
                while (skipped < offset) { val n = input.skip(offset - skipped); if (n <= 0) break; skipped += n }
                val buf = ByteArray(CHUNK)
                while (offset < item.size) {
                    if (stop()) return false
                    var len = 0
                    while (len < CHUNK) { val n = input.read(buf, len, CHUNK - len); if (n < 0) break; len += n }
                    if (len == 0) throw IllegalStateException("File shorter than expected")
                    val con = net.openConnection(URL(session)) as HttpURLConnection
                    con.requestMethod = "PUT"
                    con.doOutput = true
                    con.connectTimeout = 20_000; con.readTimeout = 60_000
                    con.setFixedLengthStreamingMode(len)
                    con.setRequestProperty("Content-Range", "bytes $offset-${offset + len - 1}/${item.size}")
                    con.outputStream.use { it.write(buf, 0, len) }
                    val code = con.responseCode
                    val range = con.getHeaderField("Range")
                    con.disconnect()
                    when (code) {
                        200, 201 -> return true
                        308 -> offset = range?.substringAfter('-')?.toLongOrNull()?.plus(1) ?: (offset + len)
                        404, 410 -> { item.session = null; update(c, item, remove = false); throw IllegalStateException("Upload session expired") }
                        403 -> { warn(c, "Google Drive is full", "Saved clips are staying on your phone until you free up space in your Google account."); throw IllegalStateException("Drive said 403") }
                        else -> throw IllegalStateException("Drive said $code")
                    }
                }
            }
            return status(net, session, item.size) == -1L
        }
        return false
    }

    /** Asks the owner's script to open an upload into Drive › Mazda 2 app › Dashcam clips. */
    private fun start(c: Context, net: Network, item: Item): String {
        val body = JSONObject().put("action", "start").put("name", item.name).put("size", item.size).put("mime", if (item.name.endsWith(".zip")) "application/zip" else "video/mp4").toString()
        val out = post(net, c.driveUrl, body)
        val o = JSONObject(out)
        val free = o.optLong("free", -1)
        p(c).edit().putLong("free", free).apply()
        TripClips.setLevel(c, o.optString("level"))
        if (free in 0 until 1_073_741_824L) warn(c, "Google Drive is nearly full",
            "%.1f GB left in your Google account. Clips keep uploading until it's full; free up space at one.google.com.".format(free / 1073741824.0))
        if (out.contains("storageQuota")) { warn(c, "Google Drive is full", "Saved clips are staying on your phone until you free up space in your Google account."); throw IllegalStateException("Drive full") }
        if (o.optString("error") == "space") { warn(c, "Google Drive is nearly full", "Trip footage is waiting on your phone until there's 2 GB free in your Google account."); throw IllegalStateException("Under 2 GB free on Drive") }
        if (o.optString("error") == "kept") { warn(c, "No room for new trip footage", "The trips you kept fill its share of Google Drive. On your PC page, raise the limit, or delete kept trips in Drive › Mazda 2 app › Trip footage › Kept."); throw IllegalStateException("Kept trips fill the limit") }
        return o.optString("url").ifEmpty { throw IllegalStateException("Drive script: ${o.optString("error", out.take(200))}") }
    }

    /** How far Google has got: bytes received, -1 when complete, -2 when the session is gone. */
    private fun status(net: Network, session: String, size: Long): Long {
        val con = net.openConnection(URL(session)) as HttpURLConnection
        con.requestMethod = "PUT"
        con.doOutput = true
        con.setFixedLengthStreamingMode(0)
        con.setRequestProperty("Content-Range", "bytes */$size")
        con.outputStream.close()
        val code = con.responseCode
        val range = con.getHeaderField("Range")
        con.disconnect()
        return when (code) {
            200, 201 -> -1L
            308 -> range?.substringAfter('-')?.toLongOrNull()?.plus(1) ?: 0L
            404, 410 -> -2L
            else -> throw IllegalStateException("Drive said $code")
        }
    }

    /** Apps Script answers a POST with a redirect to the result, which has to be fetched with GET. */
    fun post(net: Network, url: String, body: String): String {
        var con = net.openConnection(URL(url)) as HttpURLConnection
        con.instanceFollowRedirects = false
        con.requestMethod = "POST"
        con.doOutput = true
        con.connectTimeout = 20_000; con.readTimeout = 60_000
        con.setRequestProperty("Content-Type", "application/json")
        con.outputStream.use { it.write(body.toByteArray()) }
        var hops = 0
        while (con.responseCode in 301..303 || con.responseCode == 307) {
            val next = con.getHeaderField("Location") ?: break
            con.disconnect()
            if (++hops > 5) break
            con = net.openConnection(URL(next)) as HttpURLConnection
            con.instanceFollowRedirects = false
        }
        return try { con.inputStream.bufferedReader().use { it.readText() } } finally { con.disconnect() }
    }

    /** At most one warning a day. */
    fun warn(c: Context, title: String, text: String) {
        val now = System.currentTimeMillis()
        if (now - p(c).getLong("warned", 0) < 86_400_000) return
        p(c).edit().putLong("warned", now).apply()
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("drive", "Uploaded to Google Drive", NotificationManager.IMPORTANCE_DEFAULT))
        nm.notify(3, Notification.Builder(c, "drive").setSmallIcon(R.drawable.ic_launcher_fg)
            .setContentTitle(title).setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).setAutoCancel(true).build())
    }

    fun notifyDone(c: Context, n: Int) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("drive", "Uploaded to Google Drive", NotificationManager.IMPORTANCE_DEFAULT))
        nm.notify(2, Notification.Builder(c, "drive")
            .setSmallIcon(R.drawable.ic_launcher_fg)
            .setContentTitle("Uploaded to Google Drive")
            .setContentText("${if (n == 1) "1 clip is" else "All $n clips are"} in Drive › Mazda 2 app and removed from your phone.")
            .setAutoCancel(true)
            .build())
    }
}

/** Background upload, started by Android only on unmetered internet (so never on mobile data). */
class UploadJob : JobService() {
    companion object { @Volatile var busy = false }
    @Volatile private var stopped = false

    override fun onStartJob(params: JobParameters): Boolean {
        val net = params.network ?: return false
        stopped = false
        busy = true
        val prefs = getSharedPreferences("drive", MODE_PRIVATE)
        Thread {
            var again: Boolean
            try {
                val n = Drive.run(applicationContext, net) { stopped }
                prefs.edit().putInt("done", prefs.getInt("done", 0) + n).apply()
                busy = false // before looking: a clip added from here on schedules its own upload
                again = Drive.waiting(applicationContext) > 0
            } catch (e: Exception) {
                busy = false
                Log.add("Drive upload paused: $e")
                again = true
            }
            val done = prefs.getInt("done", 0)
            // Clips still being shrunk belong to the same batch: one notification at the end.
            if (!again && done > 0 && PcClips.copied(applicationContext).isEmpty() && TripClips.copied(applicationContext).isEmpty()) { Drive.notifyDone(applicationContext, done); prefs.edit().putInt("done", 0).apply() }
            if (!stopped) jobFinished(params, again)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopped = true
        busy = false
        return true // carry on when unmetered internet is back
    }
}
