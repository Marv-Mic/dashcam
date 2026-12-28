package mt.marvin.dashcam

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import androidx.media3.common.MimeTypes
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * A trip's footage, front and rear, for watching on the computer. While you drive (auto-sync), finished clips are copied
 * to the app's own space, slowly and with pauses. Whatever isn't copied when you park is picked up on the next drives.
 * The drive under way comes first, then leftovers. Once you park each clip is shrunk to 720p, and on Wi-Fi it goes to
 * Drive › Mazda 2 app › Trip footage. Nothing is shrunk during a drive, so the copying gets all of the phone.
 * Recording comes first: if the camera stops making a new clip every minute, copying ends and stays off.
 */
object TripClips {
    const val OFF = 0
    const val NEXT = 1
    const val EVERY = 2
    private const val PIECE = 4L * 1024 * 1024
    private const val KEEP_FREE = 5L * 1024 * 1024 * 1024
    private const val DAY = 86_400L

    @Volatile var running = false; private set
    @Volatile var stop = false
    /** Bluetooth is gone, the camera may still answer: only this drive's last clips are worth staying for. */
    @Volatile private var parked = false
    /** Nothing left to stay connected for. */
    @Volatile var finished = true; private set
    private var misses = 0
    /** Speed at the last position reading, to tell a parked camera from one that stopped recording. */
    @Volatile var kmh = 0f
    @Volatile private var pausedUntil = 0L

    private fun p(c: Context) = c.getSharedPreferences("tripclips", Context.MODE_PRIVATE)
    /** Clip name -> when it really started (seconds since 1970); negative once it's copied. */
    private fun plan(c: Context) = c.getSharedPreferences("tripclips_plan", Context.MODE_PRIVATE)
    private fun dir(c: Context) = File(c.filesDir, "trip").apply { mkdirs() }
    /** Originals kept a little longer, for comparing sizes. */
    private fun testDir(c: Context) = File(c.filesDir, "trip-test").apply { mkdirs() }
    private fun small(c: Context) = File(c.filesDir, "trip-small").apply { mkdirs() }

    fun mode(c: Context) = p(c).getInt("mode", NEXT)
    fun setMode(c: Context, m: Int) = p(c).edit().putInt("mode", m).remove("problem").apply()
    fun problem(c: Context) = p(c).getString("problem", "") ?: ""

    /** Copied from the camera and not yet shrunk. */
    fun copied(c: Context): List<File> = dir(c).listFiles { f -> f.name.endsWith(".MP4", true) }?.sortedBy { it.name } ?: emptyList()
    fun toShrink(c: Context) = copied(c).isNotEmpty() || !testDir(c).list().isNullOrEmpty()
    /** Clips of chosen trips that are still only on the camera. */
    fun missing(c: Context) = plan(c).all.values.count { (it as? Long ?: 0) > System.currentTimeMillis() / 1000 - 9 * DAY }

    // ------------------------------------------------------------------ which drives

    private fun ranges(c: Context): List<LongRange> = (p(c).getString("ranges", "") ?: "").split(';').mapNotNull { r ->
        val (a, b) = r.split('-').mapNotNull { it.toLongOrNull() }.takeIf { it.size == 2 } ?: return@mapNotNull null
        a..b
    }

    private fun store(c: Context, list: List<LongRange>) =
        p(c).edit().putString("ranges", list.joinToString(";") { "${it.first}-${it.last}" }).apply()

    /** The car was switched on. */
    fun driveStarted(c: Context) {
        stop = false; pausedUntil = 0; kmh = 0f; parked = false; finished = false; misses = 0
        val now = System.currentTimeMillis() / 1000
        val old = ranges(c).filter { it.last > now - 9 * DAY && it.last != Long.MAX_VALUE }
        // The camera starts recording a little before the phone connects. An open end means this drive.
        store(c, if (mode(c) == OFF || !Drive.on(c)) old else old + listOf(now - 120..Long.MAX_VALUE))
        plan(c).edit().apply { for ((k, v) in plan(c).all) if (kotlin.math.abs(v as? Long ?: 0) < now - 15 * DAY) remove(k) }.apply()
    }

    /** The car was switched off. Copying may go on for a moment, while the camera's Wi-Fi is still there. */
    fun driveEnded(c: Context) {
        val now = System.currentTimeMillis() / 1000
        val list = ranges(c)
        val open = list.lastOrNull { it.last == Long.MAX_VALUE }
        kmh = 0f; parked = true
        if (open == null) { finished = true; return }
        store(c, list.filter { it.last != Long.MAX_VALUE } + listOf(open.first..now + 60))
        // A few minutes to move the car doesn't use up "next trip".
        if (mode(c) == NEXT && now - open.first > 7 * 60) p(c).edit().putInt("mode", OFF).apply()
    }

    /** Works out which clips belong to the chosen drives. The camera's clock can be whole hours out. */
    internal fun starts(clips: List<Clip>, ranges: List<LongRange>, known: Set<String>, now: Long, zone: ZoneId): Map<String, Long> {
        fun at(t: LocalDateTime) = t.atZone(zone).toEpochSecond()
        val driving = clips.filter { !it.parking && it.lens in "FR" }
        val newest = driving.filter { it.lens == 'F' }.maxByOrNull { it.name.substringBeforeLast('.').takeLastWhile { ch -> ch != '_' }.filter(Char::isDigit).toLongOrNull() ?: 0 } ?: return emptyMap()
        val ahead = Math.round((at(newest.time) - now) / 3600.0) * 3600
        val out = HashMap<String, Long>()
        for (clip in driving) {
            if (clip.name in known) continue
            var start = at(clip.time) - ahead
            // Recorded before the clock was put right, minutes ago: it seems to come from the future.
            while (start > now + 60) start -= 3600
            if (ranges.any { start in it }) out[clip.name] = start
        }
        return out
    }

    // ------------------------------------------------------------------ copying

    /** Called every few seconds during a drive; starts the copying when there is something to do. */
    fun tick(c: Context) {
        if (running || stop || SystemClock.elapsedRealtime() < pausedUntil || ranges(c).isEmpty() || !Drive.on(c)) return
        running = true
        Thread {
            var why: String? = null
            try { why = copy(c) } catch (e: Exception) { why = "$e" }
            finally {
                if (why != null) Log.add("Trip footage: $why")
                // Three tries without an answer: the camera is asleep or out of reach.
                if (pausedUntil == Long.MAX_VALUE || parked && why != null && ++misses >= 3) finished = true
                pausedUntil = maxOf(pausedUntil, SystemClock.elapsedRealtime() + if (parked) 5_000 else 60_000)
                running = false
                PcClips.schedule(c)
            }
        }.start()
    }

    private class Watch(val c: Context) {
        private var last: LocalDateTime? = null
        private var changed = SystemClock.elapsedRealtime()
        private var checked = 0L
        private var good = 0
        /** The camera has made five clips in a row on time while being copied from: shorter breathers will do. */
        val steady get() = good >= 5

        /** Null when all is well. Otherwise what's wrong with the recording. */
        fun check(clips: List<Clip>): String? {
            checked = SystemClock.elapsedRealtime()
            // The running number, not the time, tells which is newest: the clock may have been changed.
            val newest = clips.filter { it.lens == 'F' }.maxByOrNull { number(it) } ?: return null
            val before = last
            if (newest.time != before) {
                last = newest.time
                changed = checked
                // Parked in between (the car's Bluetooth can stay on): a pause is normal then.
                if (before == null || newest.parking || clips.any { it.parking && it.time >= before && it.time <= newest.time }) return null
                val new = clips.filter { it.lens == 'F' && !it.parking && it.time > before && it.time <= newest.time }.map { it.time }.sorted()
                val gap = (listOf(before) + new).zipWithNext { a, b -> java.time.Duration.between(a, b).seconds }.maxOrNull() ?: 0
                // Hours-long steps are the clock being put right.
                if (gap <= 65) good += new.size else good = 0
                return if (gap in 90..3000) "a gap of $gap s between two clips" else null
            }
            if (newest.parking || checked - changed < 170_000) return null
            return "no new clip for ${(checked - changed) / 1000} s"
        }
        val due get() = SystemClock.elapsedRealtime() - checked > 45_000
        private fun number(x: Clip) = x.name.substringBeforeLast('.').substringAfterLast('_').filter(Char::isDigit).toLongOrNull() ?: 0
    }

    private fun battery(c: Context): Triple<Int, Boolean, Int> {
        val i = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return Triple(100, true, 0)
        val pct = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) * 100 / maxOf(1, i.getIntExtra(BatteryManager.EXTRA_SCALE, 100))
        return Triple(pct, i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0, i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10)
    }

    private fun copy(c: Context): String? {
        val power = c.getSystemService(PowerManager::class.java)
        val watch = Watch(c)
        val began = SystemClock.elapsedRealtime()
        val from = battery(c)
        var files = 0
        var bytes = 0L
        fun summary() { if (bytes > 0) { val b = battery(c); Log.add("Trip footage: $files clips, ${bytes shr 20} MB in ${(SystemClock.elapsedRealtime() - began) / 1000} s, phone battery ${from.first}% -> ${b.first}%${if (b.second) " charging" else ""}, ${from.third} -> ${b.third} °C") } }
        try {
            while (!stop && Cam.connected) {
                if (busy()) { Thread.sleep(2_000); continue }
                val clips = Cam.list()
                if (clips.isEmpty()) return "the camera gave no clip list"
                if (!parked) watch.check(clips)?.let { return alarm(c, it) }
                val now = System.currentTimeMillis() / 1000
                val known = plan(c)
                val new = starts(clips, ranges(c), known.all.keys, now, ZoneId.systemDefault())
                if (new.isNotEmpty()) known.edit().apply { new.forEach { (k, v) -> putLong(k, v) } }.apply()
                val planned = known.all
                val newest = clips.filter { it.lens == 'F' && !it.parking }.maxOfOrNull { (planned[it.name] as? Long)?.let { s -> kotlin.math.abs(s) } ?: 0 } ?: 0
                val lastParking = clips.filter { it.parking }.maxOfOrNull { it.time }
                val latest = ranges(c).maxOfOrNull { it.first } ?: 0
                // Only clips with a newer one after them are finished. This drive before leftovers, front before rear.
                val next = clips.mapNotNull { x -> (planned[x.name] as? Long)?.takeIf { it > 0 && (it < newest - 5 || now - it > 150 || lastParking != null && lastParking > x.time) }?.let { x to it } }
                    .sortedWith(compareBy({ it.second < latest }, { it.first.lens != 'F' }, { it.second })).firstOrNull()
                if (parked && (next == null || next.second < latest) && planned.none { (k, v) -> (v as? Long ?: 0) >= latest && clips.any { it.name == k } }) { finished = true; return null }
                if (next == null) { sleep(if (parked) 5_000 else 20_000); continue }
                val (clip, start) = next
                if (dir(c).usableSpace - clip.size < KEEP_FREE) { pausedUntil = Long.MAX_VALUE; return "the phone has under 5 GB free, not copying" }
                val part = File(dir(c), clip.name + ".part")
                if (part.length() > clip.size) part.delete()
                java.io.FileOutputStream(part, true).use { out ->
                    var at = part.length()
                    while (at < clip.size) {
                        if (stop) return null
                        if (busy() || power.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE) { Thread.sleep(3_000); continue }
                        val b = battery(c)
                        if (b.first < 25 && !b.second) { pausedUntil = SystemClock.elapsedRealtime() + 10 * 60_000; return "phone battery at ${b.first}%, pausing" }
                        if (!parked && watch.due) { val l = Cam.list(); if (l.isNotEmpty()) watch.check(l)?.let { return alarm(c, it) } }
                        val t = SystemClock.elapsedRealtime()
                        val want = minOf(PIECE, clip.size - at)
                        val data = Gps.range(clip.path, at, at + want - 1)
                        if (data == null || data.size < want) return "lost the camera at clip ${clip.name}, carrying on later"
                        out.write(data)
                        at += data.size; bytes += data.size
                        // A breather after each piece, so the camera is never kept fully busy.
                        Thread.sleep((SystemClock.elapsedRealtime() - t) / (if (watch.steady) 10 else 3) + 50)
                    }
                }
                if (!part.renameTo(File(dir(c), "trip_${start}_${clip.name}"))) return "couldn't store ${clip.name}"
                known.edit().putLong(clip.name, -start).apply()
                files++
            }
        } finally { summary() }
        return null
    }

    private fun sleep(ms: Long) { val until = SystemClock.elapsedRealtime() + ms; while (!stop && SystemClock.elapsedRealtime() < until) Thread.sleep(1_000) }
    /** You're using the camera yourself, or the trip log is being read: those go first. */
    private fun busy() = Trips.syncing || SaveService.running || Thumbs.paused || PcClipsService.running

    /** The camera isn't recording as it should: let go of it, and stay off until switched on again. */
    private fun alarm(c: Context, what: String): String {
        pausedUntil = Long.MAX_VALUE
        if (kmh < 8) return "$what while standing still, not copying any more this drive"
        store(c, emptyList())
        p(c).edit().putInt("mode", OFF).putString("problem", "Stopped by itself: the camera had $what while copying.").apply()
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("tripclips", "Trip footage problems", NotificationManager.IMPORTANCE_DEFAULT))
        nm.notify(6, Notification.Builder(c, "tripclips").setSmallIcon(R.drawable.ic_launcher_fg)
            .setContentTitle("Trip footage switched itself off")
            .setStyle(Notification.BigTextStyle().bigText("The dashcam had $what while clips were being copied. Check that it's recording when you're parked."))
            .setContentText("Check that the dashcam is recording when you're parked.").setAutoCancel(true).build())
        return "$what, switched off"
    }

    // ------------------------------------------------------------------ shrinking, once parked

    /** The three sizes to choose from on the computer. The rear gets fewer bits and no sound; the front has the sound. */
    private fun size(level: String, rear: Boolean, mime: String) = PcClips.Size(mime, when (level) {
        "b" -> if (rear) 700_000 else 1_300_000
        "c" -> if (rear) 450_000 else 800_000
        else -> if (rear) 1_000_000 else 2_000_000
    }, fps = if (level == "c") 15 else 0, sound = !rear, key = 2f)

    private fun level(c: Context) = p(c).getString("level", "a") ?: "a"
    /** The size picked on the computer; the Drive script passes it on with its answers. */
    fun setLevel(c: Context, l: String) { if (l in listOf("a", "b", "c") && (l != p(c).getString("level", ""))) p(c).edit().putString("level", l).apply() }

    private fun rear(f: File) = f.name.substringBeforeLast('.').endsWith("R", true)

    /** Shrinks one clip and queues it for Drive under [name]. True when it's done, null when stopped. */
    private fun shrink(c: Context, f: File, name: String, level: String, stopped: () -> Boolean): Boolean? {
        val out = File(small(c), name)
        val began = System.currentTimeMillis()
        // H.265 looks better at this size; H.264 is the fallback.
        for (mime in listOf(MimeTypes.VIDEO_H265, MimeTypes.VIDEO_H264)) {
            out.delete()
            val problem = PcClips.shrink(c, f, out, size(level, rear(f), mime), stopped)
            if (stopped()) { out.delete(); return null }
            if (problem == null && out.length() > 0) {
                Log.add("Trip footage: $name ($level) ${f.length() shr 20} MB -> ${out.length() shr 10} KB in ${(System.currentTimeMillis() - began) / 1000} s")
                Drive.enqueue(c, Uri.fromFile(out), name, out.length())
                return true
            }
            Log.add("Trip footage: $name as $mime: $problem")
        }
        out.delete()
        return false
    }

    /** Once: three moments of the first trip, in all three sizes, to compare on the computer. */
    private fun testPicks(c: Context): List<String> {
        if (p(c).getBoolean("tested", false) || p(c).contains("level")) return emptyList()
        val (rears, fronts) = copied(c).partition { rear(it) }
        var picks = p(c).getString("picks", null)?.split('/')
        if (picks == null) {
            if (fronts.size < 5) return emptyList()
            val pairs = fronts.filter { f -> rears.any { kotlin.math.abs(at(it) - at(f)) <= 3 } }.ifEmpty { fronts }
            picks = listOf(1, 2, 3).map { pairs[pairs.size * it / 4] }.distinct()
                .flatMap { f -> listOfNotNull(f, rears.firstOrNull { kotlin.math.abs(at(it) - at(f)) <= 3 }) }.map { it.name }
            p(c).edit().putString("picks", picks.joinToString("/")).apply()
        }
        return picks
    }

    private fun sizeTest(c: Context, picks: List<String>, stopped: () -> Boolean) {
        val files = testDir(c).listFiles().orEmpty()
        if (picks.isEmpty()) { files.forEach { it.delete() }; return }
        if (files.isEmpty()) return
        for (name in picks) for (l in listOf("a", "b", "c")) {
            val f = File(testDir(c), name)
            val to = name.replaceFirst("trip_", "test_${l}_")
            if (p(c).getBoolean(to, false) || !f.exists()) continue
            shrink(c, f, to, l, stopped) ?: return
            p(c).edit().putBoolean(to, true).apply()
        }
        p(c).edit().putBoolean("tested", true).apply()
        files.forEach { it.delete() }
    }

    private fun at(f: File) = f.name.split('_')[1].toLong()
    private val shrinking = java.util.concurrent.locks.ReentrantLock()

    /** Newest drive first, front before rear. Each clip is queued for Drive as soon as it's ready. */
    fun shrinkAll(c: Context, stopped: () -> Boolean) {
        if (!shrinking.tryLock()) return // already at it
        try {
            val picks = testPicks(c)
            val latest = ranges(c).maxOfOrNull { it.first } ?: 0
            for (f in copied(c).sortedWith(compareBy({ at(it) < latest }, { rear(it) }, { at(it) }))) {
                if (stopped()) return
                shrink(c, f, f.name, level(c), stopped) ?: return
                // The original is still on the camera.
                if (f.name !in picks || !f.renameTo(File(testDir(c), f.name))) f.delete()
            }
            if (!stopped()) sizeTest(c, picks, stopped)
        } finally { shrinking.unlock() }
    }

    /** Right after a drive, without waiting for Wi-Fi. */
    fun shrinkNow(c: Context, stopped: () -> Boolean) {
        val began = SystemClock.elapsedRealtime()
        val n = copied(c).size
        if (n == 0) return
        shrinkAll(c) { stopped() || SystemClock.elapsedRealtime() - began > 2 * 3600_000L || battery(c).let { it.first < 15 && !it.second } }
        val b = battery(c)
        Log.add("Trip footage: ${n - copied(c).size} of $n clips shrunk in ${(SystemClock.elapsedRealtime() - began) / 60_000} min, phone battery ${b.first}%, ${b.third} °C")
    }
}
