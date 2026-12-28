package mt.marvin.dashcam

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.Network
import android.util.Base64
import mt.marvin.dashcam.Drive.driveUrl
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * One file with everything the app has collected: trips, fill-ups, battery voltage, parking spot and settings.
 * It goes to the owner's own Google Drive (› Mazda 2 app › Backups) after a drive, on Wi-Fi only, or wherever they
 * choose to save it. Reading it back always goes through Android's file picker and the owner's Google sign-in:
 * the Drive script can take a backup in, but never hands one out.
 */
object Backup {
    private const val JOB = 43
    private const val APP = "mazda2"
    const val FILE_NAME = "Mazda 2 backup.json.gz"

    /** GPS points, one file per source; restoring adds the lines this phone doesn't have. */
    private val FILES = listOf("trips.csv", "live.csv", "volts.csv", "bt.csv")

    private fun p(c: Context) = c.getSharedPreferences("backup", Context.MODE_PRIVATE)
    private fun prefs(c: Context, name: String) = c.getSharedPreferences(name, Context.MODE_PRIVATE)

    fun lastDone(c: Context) = p(c).getLong("done", 0)
    fun lastProblem(c: Context) = p(c).getString("problem", "") ?: ""

    fun hasData(c: Context) = File(c.filesDir, "trips.csv").exists() || File(c.filesDir, "live.csv").exists() || Car.fills(c).isNotEmpty()

    // ------------------------------------------------------------------ making one

    fun make(c: Context): ByteArray {
        val o = JSONObject().put("app", APP).put("version", 1).put("made", System.currentTimeMillis() / 1000)
        val files = JSONObject()
        for (f in FILES) File(c.filesDir, f).let { if (it.exists()) files.put(f, it.readText()) }
        o.put("files", files)
        o.put("seen", JSONObject(prefs(c, "gps_seen3").all))
        o.put("fills", JSONArray(prefs(c, "car").getString("fills", "[]")))
        val car = prefs(c, "car")
        o.put("costs", JSONObject().apply { for (k in listOf("tyre", "service", "pump")) if (car.contains(k)) put(k, car.getFloat(k, 0f).toDouble()) })
        Park.get(c)?.let { o.put("park", JSONObject().put("lat", it.lat).put("lon", it.lon).put("t", it.epoch)) }
        // The camera's Wi-Fi name but not its password: a changed password is typed in once on the new phone.
        o.put("camera", JSONObject().put("ssid", Cam.prefs(c).getString("ssid", "") ?: "").put("delete_after", Cam.prefs(c).getBoolean("delete_after", false)))
        o.put("drive", c.driveUrl)
        o.put("view", view(c))
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(o.toString().toByteArray()) }
        return out.toByteArray()
    }

    /** The same data worked out and ready to show, for the page on the computer. */
    private fun view(c: Context): JSONObject {
        val trips = JSONArray()
        for (t in Trips.trips(c)) trips.put(JSONObject().put("start", t.start).put("end", t.end).put("km", t.km).put("max", t.maxKmh.toDouble()).put("p", t.thinned()).put("t", t.times()))
        val volts = JSONArray()
        for (r in Battery.all(c)) volts.put(JSONArray().put(r.epoch).put("%.2f".format(java.util.Locale.US, r.volts).toDouble()))
        return JSONObject().put("trips", trips).put("volts", volts).put("costPerKm", Car.costPerKm(c)).put("lPer100", Car.stats(c)?.lPer100 ?: JSONObject.NULL)
    }

    // ------------------------------------------------------------------ putting one back

    class Contents(val json: JSONObject) {
        val made get() = json.optLong("made")
        val trips get() = json.optJSONObject("view")?.optJSONArray("trips")?.length() ?: 0
        val fills get() = json.optJSONArray("fills")?.length() ?: 0
    }

    /** Null when the file isn't one of this app's backups. */
    fun open(bytes: ByteArray): Contents? = try {
        val o = JSONObject(GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes() }.toString(Charsets.UTF_8))
        if (o.optString("app") == APP && o.has("files")) Contents(o) else null
    } catch (e: Exception) { Log.add("Backup: couldn't open the file: $e"); null }

    /** Adds the backup to what's on this phone; nothing here is removed, so doing it twice is harmless. */
    fun restore(c: Context, b: Contents) {
        val o = b.json
        val files = o.getJSONObject("files")
        for (f in FILES) {
            val text = files.optString(f)
            if (text.isEmpty()) continue
            synchronized(if (f == "volts.csv") Battery else Trips) {
                val file = File(c.filesDir, f)
                val have = if (file.exists()) file.readLines().filter { it.isNotBlank() } else emptyList()
                val all = LinkedHashSet(have).apply { addAll(text.lines().filter { it.isNotBlank() }) }
                val tmp = File(c.filesDir, "$f.new")
                tmp.writeText(all.joinToString("") { "$it\n" })
                if (!tmp.renameTo(file)) throw java.io.IOException("Couldn't write $f")
            }
        }
        val seen = o.optJSONObject("seen") ?: JSONObject()
        prefs(c, "gps_seen3").let { sp ->
            val e = sp.edit()
            for (k in seen.keys()) if (!sp.contains(k)) e.putString(k, seen.getString(k))
            e.apply()
        }
        val have = Car.fills(c)
        val fills = o.optJSONArray("fills") ?: JSONArray()
        for (i in 0 until fills.length()) {
            val x = fills.getJSONObject(i)
            val f = Car.Fill(x.getLong("t"), x.getInt("odo"), x.getDouble("l"), x.getDouble("eur"), x.optBoolean("full", true))
            if (have.none { it.time == f.time && it.odo == f.odo }) Car.add(c, f)
        }
        // Settings only fill gaps: what was chosen on this phone stays.
        val car = prefs(c, "car")
        o.optJSONObject("costs")?.let { k -> for (n in k.keys()) if (!car.contains(n)) car.edit().putFloat(n, k.getDouble(n).toFloat()).apply() }
        o.optJSONObject("park")?.let { Park.save(c, it.getDouble("lat"), it.getDouble("lon"), it.getLong("t")) }
        o.optJSONObject("camera")?.let { k ->
            val cam = Cam.prefs(c)
            val e = cam.edit()
            if (cam.getString("ssid", null).isNullOrEmpty() && k.optString("ssid").isNotEmpty()) e.putString("ssid", k.getString("ssid"))
            if (!cam.contains("delete_after")) e.putBoolean("delete_after", k.optBoolean("delete_after"))
            e.apply()
        }
        val url = o.optString("drive")
        if (!Drive.on(c) && url.startsWith("https://script.google.com/")) c.driveUrl = url
        Log.add("Backup: restored ${b.trips} trips and ${b.fills} fill-ups")
    }

    // ------------------------------------------------------------------ sending to Drive

    /** Backs up once the phone is on Wi-Fi with internet (never mobile data). Several calls in a row make one backup. */
    fun schedule(c: Context, now: Boolean = false) {
        if (!Drive.on(c) || !hasData(c)) return
        c.getSystemService(JobScheduler::class.java).schedule(JobInfo.Builder(JOB, ComponentName(c, BackupJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
            .setMinimumLatency(if (now) 0 else 60_000)
            .setPersisted(true)
            .setBackoffCriteria(15 * 60_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            .build())
    }

    /** True when it's done or trying again won't help. */
    fun send(c: Context, net: Network): Boolean {
        val data = make(c)
        val body = JSONObject().put("action", "backup").put("self", c.driveUrl).put("data", Base64.encodeToString(data, Base64.NO_WRAP)).toString()
        val reply = try { JSONObject(Drive.post(net, c.driveUrl, body)) } catch (e: Exception) {
            Log.add("Backup: couldn't reach Google Drive: $e")
            return false
        }
        val error = reply.optString("error")
        TripClips.setLevel(c, reply.optString("level"))
        if (reply.optBoolean("ok")) {
            p(c).edit().putLong("done", System.currentTimeMillis()).remove("problem").apply()
            Log.add("Backup: ${data.size / 1024} KB saved to Google Drive")
            return true
        }
        p(c).edit().putString("problem", if (error == "unknown action") "update" else error.ifEmpty { "No answer from the Drive script" }).apply()
        Log.add("Backup: Drive script said ${error.take(200)}")
        return error == "unknown action" // the script in Drive is still the old one
    }
}

/** Sends the backup, started by Android only on unmetered internet. */
class BackupJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val net = params.network ?: return false
        Thread {
            val done = try { Backup.send(applicationContext, net) } catch (e: Exception) { Log.add("Backup failed: $e"); false }
            jobFinished(params, !done)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters) = true
}
