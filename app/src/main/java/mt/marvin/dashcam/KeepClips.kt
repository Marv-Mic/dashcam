package mt.marvin.dashcam

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.net.Network
import android.provider.MediaStore
import org.json.JSONObject
import mt.marvin.dashcam.Drive.driveUrl
import java.io.File
import java.security.SecureRandom

/**
 * "Keep" on the PC page: the camera's own files of a moment, saved to the phone's gallery.
 * The phone holds on to recent originals, so most are saved on the spot; the others are fetched first thing on the next drive.
 * "Keep" on a driving clip in the app joins the same list, so the PC page shows it and holds on to its small copy.
 * The Drive address answers only with names of kept clips, and only to the key made on this phone.
 */
object KeepClips {
    private const val JOB = 45
    private const val SOON = 46
    private const val DAY = 86_400L

    private fun p(c: Context) = c.getSharedPreferences("keepclips", Context.MODE_PRIVATE)
    /** Kept clip (its name in Drive) -> "want", "saved" or "gone". The last two are dropped once the PC page knows. */
    private fun list(c: Context) = c.getSharedPreferences("keepclips_list", Context.MODE_PRIVATE)
    private fun key(c: Context) = p(c).getString("key", null) ?: ByteArray(32).also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it) }.also { p(c).edit().putString("key", it).commit() }

    /** The camera's name for a clip in Drive: trip_<start>_<name>. */
    fun cameraName(name: String) = name.split('_', limit = 3).last()
    fun wanted(c: Context): List<String> = list(c).all.filterValues { it == "want" }.keys.sorted()
    fun gone(c: Context, name: String) { Log.add("Keep: $name is no longer on the camera"); list(c).edit().putString(name, "gone").apply(); soon(c) }

    private fun mine(c: Context) = p(c).getStringSet("mine", emptySet())!!
    private fun saved(c: Context, name: String) { list(c).edit().putString(name, "saved").apply(); Saved.add(c, cameraName(name)) }

    /** Kept in the app: on the list before the copying starts, so a lost connection only delays it. */
    fun request(c: Context, names: List<String>) {
        val new = names.filter { !list(c).contains(it) }
        if (new.isEmpty()) return
        list(c).edit().apply { new.forEach { putString(it, "want") } }.apply()
        p(c).edit().putStringSet("mine", mine(c) + new).putLong("drive", System.currentTimeMillis() / 1000).apply()
        watch(c)
    }

    /** The app has just put this original in the gallery itself. */
    fun done(c: Context, name: String) { Log.add("Keep: $name kept in the app"); saved(c, name); soon(c) }

    /** Puts an original in the gallery. */
    @Synchronized fun save(c: Context, f: File, name: String) {
        if (list(c).getString(name, "") == "saved") return
        if (Saved.has(c, cameraName(name))) { saved(c, name); return }
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, cameraName(name))
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Dashcam")
            put(MediaStore.Video.Media.DATE_TAKEN, name.split('_')[1].toLong() * 1000)
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val r = c.contentResolver
        val uri = r.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: throw IllegalStateException("Gallery refused the file")
        var ok = false
        try {
            val n = f.inputStream().use { i -> r.openOutputStream(uri)!!.use { o -> i.copyTo(o, 1 shl 20) } }
            if (n != f.length()) throw IllegalStateException("only $n of ${f.length()} bytes stored")
            r.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            ok = true
        } finally { if (!ok) r.delete(uri, null, null) }
        saved(c, name)
        Log.add("Keep: $name saved to the gallery (${f.length() shr 20} MB)")
    }

    // ------------------------------------------------------------------ hearing about it

    /** After a drive: looks for kept clips on Wi-Fi for as long as that drive can still be on the camera. */
    fun watch(c: Context) {
        if (!Drive.on(c)) return
        p(c).edit().putLong("drive", System.currentTimeMillis() / 1000).apply()
        val js = c.getSystemService(JobScheduler::class.java)
        if (js.getPendingJob(JOB) == null) js.schedule(JobInfo.Builder(JOB, ComponentName(c, KeepJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).setPeriodic(15 * 60_000L).setPersisted(true).build())
    }

    fun soon(c: Context) {
        if (!Drive.on(c) || System.currentTimeMillis() / 1000 - p(c).getLong("drive", 0) > 15 * DAY) return
        c.getSystemService(JobScheduler::class.java).schedule(JobInfo.Builder(SOON, ComponentName(c, KeepJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).build())
    }

    fun run(c: Context, net: Network, periodic: Boolean) {
        val now = System.currentTimeMillis() / 1000
        if (periodic) {
            val since = now - p(c).getLong("drive", 0)
            if (since > 15 * DAY) { c.getSystemService(JobScheduler::class.java).cancel(JOB); return }
            // Every quarter of an hour for three days, then once an hour.
            if (since > 3 * DAY && now - p(c).getLong("asked", 0) < 55 * 60) return
        }
        if (ask(c, net)) ask(c, net) // tell it what was just saved
    }

    /** True when something was saved that the PC page doesn't know about yet. */
    @Synchronized private fun ask(c: Context, net: Network): Boolean {
        val told = list(c).all.filterValues { it != "want" }
        val added = mine(c).toList()
        val body = JSONObject().put("action", "keeps").put("key", key(c)).put("done", JSONObject(told)).put("add", org.json.JSONArray(added)).toString()
        val o = JSONObject(Drive.post(net, c.driveUrl, body))
        if (!o.optBoolean("ok")) {
            val e = o.optString("error")
            if (e != p(c).getString("error", "")) { p(c).edit().putString("error", e).apply(); Log.add("Keep: the Drive script said ${e.take(100)}") }
            return false
        }
        p(c).edit().putLong("asked", System.currentTimeMillis() / 1000).remove("error").putStringSet("mine", mine(c) - added.toSet()).apply()
        list(c).edit().apply { told.keys.forEach { remove(it) } }.apply()
        var saved = false
        val names = o.optJSONArray("keep") ?: return false
        for (i in 0 until names.length()) {
            val name = names.getString(i)
            if (!NAME.matches(name)) continue
            if (list(c).getString(name, "") != "want") { list(c).edit().putString(name, "want").apply(); Log.add("Keep: $name asked for on the PC") }
        }
        for (name in wanted(c)) {
            val f = TripClips.original(c, name) ?: continue
            try { save(c, f, name); saved = true } catch (e: Exception) { Log.add("Keep: couldn't save $name: $e") }
        }
        return saved
    }
    private val NAME = Regex("trip_\\d{10}_[\\w-]{8,40}\\.mp4", RegexOption.IGNORE_CASE)
}

/** Started by Android only on unmetered internet. */
class KeepJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val net = params.network ?: return false
        Thread {
            try { KeepClips.run(applicationContext, net, params.jobId == 45) } catch (e: Exception) { Log.add("Keep: $e") }
            jobFinished(params, false)
        }.start()
        return true
    }
    override fun onStopJob(params: JobParameters) = false
}
