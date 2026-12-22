package mt.marvin.dashcam

import android.content.Context
import java.io.File

/** The car battery's voltage as the camera measures it on its power cable (cmd 9344), logged while connected. */
object Battery {
    class Reading(val epoch: Long, val volts: Float)

    private fun file(c: Context) = File(c.filesDir, "volts.csv")

    /** Asks the camera and writes the reading down. */
    fun read(c: Context): Float? {
        val r = try { Cam.get("/?custom=1&cmd=9344", 5000, quiet = true) } catch (_: Exception) { return null }
        val v = parse(r)
        if (v == null) { Log.add("Battery: couldn't read a voltage from: ${r.take(200)}"); return null }
        add(c, Reading(System.currentTimeMillis() / 1000, v))
        return v
    }

    /** The voltage in the reply, whether it's written as 14.50, 145, 1450 or 14500. */
    internal fun parse(reply: String): Float? {
        for (name in listOf("String", "Value", "Voltage", "Status")) {
            val n = Cam.tag(reply, name)?.let { Regex("\\d+(\\.\\d+)?").find(it)?.value?.toFloatOrNull() } ?: continue
            for (div in listOf(1f, 10f, 100f, 1000f)) if (n / div in 6f..18f) return n / div
        }
        return null
    }

    @Synchronized private fun add(c: Context, r: Reading) =
        file(c).appendText("${r.epoch},${"%.2f".format(java.util.Locale.US, r.volts)}\n")

    @Synchronized fun all(c: Context): List<Reading> {
        val f = file(c)
        if (!f.exists()) return emptyList()
        return f.readLines().mapNotNull { l ->
            val p = l.split(',')
            val t = p[0].toLongOrNull(); val v = p.getOrNull(1)?.toFloatOrNull()
            if (t == null || v == null) null else Reading(t, v)
        }.sortedBy { it.epoch }
    }

    /** Readings of the newest drive: everything after the last gap of more than 10 minutes. */
    fun lastDrive(all: List<Reading>): List<Reading> {
        var from = all.lastIndex
        while (from > 0 && all[from].epoch - all[from - 1].epoch <= 600) from--
        return if (all.isEmpty()) all else all.subList(from, all.size)
    }

    /** What a 12 V battery's voltage means in plain words. */
    fun meaning(v: Float) = when {
        v > 15.2f -> "Higher than normal"
        v >= 13f -> "Charging"
        v >= 12.4f -> "Good, not charging right now"
        v >= 12f -> "A little low"
        else -> "Low"
    }
}
