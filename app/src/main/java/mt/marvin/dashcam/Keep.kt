package mt.marvin.dashcam

import android.content.Context
import java.time.Instant
import java.time.ZoneId

/**
 * Keeps the camera set the way Marvin chose. The camera has been seen going back to other values between drives,
 * so on every connection the chosen ones are checked and put back, and anything that changed is written in the log.
 */
object Keep {
    /**
     * Films the first 4 hours at a low bitrate, so a knock is there with what came before it and only knocks are locked.
     * After that, or at 12.4 V if that comes first, it sleeps at a tenth of the power and wakes on impact only, to last for days before the hardwire kit cuts the power at 12.2 V. Medium impact sensitivity, 90 s delay, no alert afterwards.
     * The cut-off and the kind of hybrid go first: the camera only takes hybrid mode once those are set.
     */
    val PARKING = listOf(9343 to 1, 8232 to 5, 9341 to 0, 8205 to 1, 8204 to 2, 8233 to 1, 9349 to 0)
    private val KEPT = PARKING.map { it.first }

    /** What the camera had before the parking setup, for Undo. */
    fun before(c: Context): List<Pair<Int, Int>> = (p(c).getString("before", "") ?: "").split(',').mapNotNull {
        val (k, v) = it.split('=').takeIf { x -> x.size == 2 } ?: return@mapNotNull null
        k.toInt() to v.toInt()
    }
    fun setBefore(c: Context, values: List<Pair<Int, Int>>) = p(c).edit().putString("before", values.joinToString(",") { "${it.first}=${it.second}" }).apply()

    private fun p(c: Context) = c.getSharedPreferences("keep", Context.MODE_PRIVATE)

    /** Remembers a setting chosen in the app, so the newest choice is the one that's kept. */
    fun chose(c: Context, cmd: Int, value: Int) {
        if (cmd in KEPT) p(c).edit().putInt("want$cmd", value).apply()
        // Picking another zone or daylight saving by hand turns the automatic clock off until "Fix the time".
        if (cmd == 8212 || cmd == 9323) p(c).edit().putBoolean("clock", false).apply()
    }

    fun keepClock(c: Context) = p(c).edit().putBoolean("clock", true).apply()

    @Synchronized fun check(c: Context) {
        val s = Cam.status()
        if (s.isEmpty()) return
        val prefs = p(c)
        if (!prefs.contains("last")) {
            // First run: if the camera already has the parking preset or the right time zone, those were his choice.
            if (PARKING.all { (id, v) -> s[id] == v }) PARKING.forEach { (id, v) -> chose(c, id, v) }
            if (clockMatches(s)) keepClock(c)
        } else {
            val old = prefs.getString("last", "")!!.split(',').mapNotNull { it.split('=').takeIf { x -> x.size == 2 } }.associate { it[0] to it[1] }
            val changed = s.filter { (k, v) -> old["$k"] != null && old["$k"] != "$v" }
            if (changed.isNotEmpty()) Log.add("Camera settings changed since last time: " + changed.entries.take(20).joinToString(" ") { (k, v) -> "$k:${old["$k"]}>$v" })
        }
        val fix = ArrayList<Pair<Int, Int>>()
        for (id in KEPT) if (prefs.contains("want$id")) fix += id to prefs.getInt("want$id", 0)
        if (prefs.getBoolean("clock", false)) { val (_, zone, dst) = phoneZone(); if (zone != null) fix += 8212 to zone; fix += 9323 to dst }
        if (CarSync.car(c) != null) fix += 9227 to 1 // auto-sync needs voice control
        for ((id, v) in fix) if (s[id] != null && s[id] != v) Log.add("Put setting $id back from ${s[id]} to $v -> ${Cam.set(id, v)}")
        remember(c)
    }

    /** What the camera is set to now, to compare with next time. */
    fun remember(c: Context) {
        val s = Cam.status()
        if (s.isNotEmpty()) p(c).edit().putString("last", s.entries.joinToString(",") { "${it.key}=${it.value}" }).apply()
    }

    /** The phone's zone as the camera names it, its number in the camera's list, and daylight saving on or off. */
    fun phoneZone(): Triple<String, Int?, Int> {
        val rules = ZoneId.systemDefault().rules
        val now = Instant.now()
        val std = rules.getStandardOffset(now).totalSeconds
        val label = "GMT" + (if (std < 0) "-" else "+") + (Math.abs(std) / 3600) + (if (Math.abs(std) % 3600 != 0) ":%02d".format(Math.abs(std) % 3600 / 60) else "")
        val zone = Settings.groups.flatMap { it.items }.firstOrNull { it.cmd == 8212 }?.options?.firstOrNull { it.second == label }?.first
        return Triple(label, zone, if (rules.isDaylightSavings(now)) 1 else 0)
    }

    /** False when the clocks change, so "Fix the time" comes back by itself in March and October. */
    fun clockMatches(s: Map<Int, Int>): Boolean {
        val (_, zone, dst) = phoneZone()
        return s[9323] == dst && (zone == null || s[8212] == zone)
    }
}
