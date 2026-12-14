package mt.marvin.dashcam

import java.time.LocalDateTime

/** One file on the camera, e.g. 2026_1213_184200_0042PF.MP4 (P = parking, E = event, F/R = front/rear). */
class Clip(
    val name: String,
    val path: String,
    val size: Long,
    val time: LocalDateTime,
    val lens: Char,
    val locked: Boolean,
    val parking: Boolean,
) {
    companion object {
        private val RE = Regex("^(\\d{4})_?(\\d{2})(\\d{2})_?(\\d{2})(\\d{2})(\\d{2})_(\\d*)([A-Za-z]*)\\.MP4$", RegexOption.IGNORE_CASE)

        fun parse(name: String, path: String, size: Long, readOnly: Boolean): Clip? {
            val m = RE.find(name) ?: return null
            val g = m.groupValues
            val time = try {
                LocalDateTime.of(g[1].toInt(), g[2].toInt(), g[3].toInt(), g[4].toInt(), g[5].toInt(), g[6].toInt())
            } catch (_: Exception) { return null }
            val letters = g[8].uppercase()
            val lens = letters.lastOrNull() ?: 'F'
            val prefix = letters.dropLast(1)
            val p = path.uppercase()
            return Clip(
                name, path, size, time, lens,
                locked = readOnly || p.contains("/RO/") || prefix.contains('E'),
                parking = p.contains("/PARKING/") || prefix.contains('P'),
            )
        }
    }
}

/** Front and rear files recorded at the same moment, shown as one row. */
class Capture(val time: LocalDateTime) {
    val files = java.util.TreeMap<Char, Clip>(compareBy<Char> { "FRTI".indexOf(it).let { i -> if (i < 0) 9 else i } })
    val locked get() = files.values.any { it.locked }
    /** A parking "impact" right before you drove off: almost always you closing the door. */
    var doorSlam = false
    /** Locked clips worth looking at: everything locked except likely door slams. */
    val important get() = locked && !doorSlam
    val parking get() = files.values.any { it.parking }
    val size get() = files.values.sumOf { it.size }
    val key get() = files.values.first().name.substringBeforeLast('_')
    val front get() = files['F'] ?: files.values.first()
    val rear get() = files['R'] ?: files.values.firstOrNull { it !== front }

    companion object {
        fun group(clips: List<Clip>): List<Capture> {
            val out = ArrayList<Capture>()
            for (c in clips.sortedByDescending { it.time }) {
                // Same start time (allowing a second of drift) and lens not taken yet = same capture.
                val hit = out.lastOrNull { cap ->
                    !cap.files.containsKey(c.lens) &&
                        kotlin.math.abs(java.time.Duration.between(cap.time, c.time).seconds) <= 1
                }
                (hit ?: Capture(c.time).also { out += it }).files[c.lens] = c
            }
            // Door slams: a locked parking clip followed within 3 minutes by normal driving footage.
            val driving = out.filter { !it.parking }.map { it.time }
            for (cap in out) {
                if (!cap.parking || !cap.locked) continue
                cap.doorSlam = driving.any { d ->
                    val gap = java.time.Duration.between(cap.time, d).seconds
                    gap in 0..180
                }
            }
            return out
        }
    }
}
