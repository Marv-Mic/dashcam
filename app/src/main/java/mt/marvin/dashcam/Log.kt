package mt.marvin.dashcam

import android.content.Context
import android.content.Intent
import android.os.Build
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** A short record of what the camera said, so a problem in the car can be shared and fixed later. */
object Log {
    private val lines = ArrayDeque<String>()
    private val fmt = DateTimeFormatter.ofPattern("HH:mm:ss")

    @Synchronized fun add(s: String) {
        lines.addLast("${LocalDateTime.now().format(fmt)} $s")
        while (lines.size > 300) lines.removeFirst()
    }

    @Synchronized fun text() = lines.joinToString("\n")

    /** Calls each part of the camera interface and writes down what came back. */
    fun runTest(): String {
        val r = StringBuilder()
        fun line(ok: Boolean?, s: String) { r.append(when (ok) { true -> "✓ "; false -> "✗ "; null -> "· " }).append(s).append('\n') }
        line(null, "Phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}")
        if (!Cam.connected) { line(false, "Not connected to the dashcam's Wi-Fi"); return r.toString() }
        line(true, "Connected, camera at ${Cam.host}, model ${Cam.model}")
        fun step(name: String, f: () -> String) {
            try { line(true, "$name: ${f().take(1500)}") } catch (e: Exception) { line(false, "$name: ${e.javaClass.simpleName} ${e.message}") }
        }
        step("Firmware") { Cam.tag(Cam.cmd(3012), "String") ?: "no answer" }
        step("Free space") { Cam.freeBytes()?.let { "${it shr 20} MB" } ?: "no answer" }
        step("Card") { Cam.tag(Cam.cmd(3024), "Value") ?: "no answer" }
        step("Lenses") { Cam.cmd(8260).replace(Regex("\\s+"), " ") }
        var clips: List<Clip> = emptyList()
        step("Clip list") {
            clips = Cam.list()
            "${clips.size} files, ${clips.count { it.locked }} locked, ${clips.count { it.parking }} parking, lenses ${clips.map { it.lens }.toSet()}"
        }
        clips.firstOrNull()?.let { c ->
            step("Example file") { "${c.name} at ${c.path}" }
            step("Thumbnail from camera") { Cam.thumb(c.path)?.let { "${it.size} bytes" } ?: "none" }
            step("Thumbnail from video") { Frame.grab(c)?.let { "${it.width}x${it.height}" } ?: "none" }
            step("Partial read") {
                Cam.lock.lock()
                try {
                    val (con, input) = Cam.stream(c.path, 0)
                    try {
                        val b = ByteArray(64); val n = input.read(b)
                        "HTTP ${con.responseCode}, ${con.contentLengthLong} bytes, range=${con.getHeaderField("Accept-Ranges")}, first ${n} read"
                    } finally { input.close(); con.disconnect() }
                } finally { Cam.lock.unlock() }
            }
        }
        // Newest finished front clip (the very newest may still be recording).
        clips.filter { it.lens == 'F' }.sortedBy { it.time }.let { if (it.size > 1) it.dropLast(1) else it }.lastOrNull()?.let { c ->
            step("GPS in ${c.name}") {
                val pts = Gps.read(c.path, every = 20)
                when {
                    pts == null -> "couldn't read"
                    pts.isEmpty() -> "no positions (GPS off or no fix?)"
                    else -> "${pts.size} positions, first ${"%.4f".format(pts[0].lat)},${"%.4f".format(pts[0].lon)} at ${pts[0].kmh.toInt()} km/h"
                }
            }
        }
        step("Live view address") { Cam.cmd(2019).replace(Regex("\\s+"), " ") }
        r.append("\nFULL CAMERA DUMP\n")
        val known = Settings.groups.flatMap { it.items }.associateBy { it.cmd }
        val values = try { Cam.status() } catch (_: Exception) { emptyMap() }
        val unknown = values.keys.filter { it !in known && it !in Settings.NOT_SETTINGS }.sorted()
        r.append("In the app: ${values.keys.count { it in known }}. Not mapped yet: ${unknown.joinToString(" ") { "$it=${values[it]}" }}\n")
        // Read-only queries only. 3002 = list of supported commands, 3031 = the camera's own menu with option names.
        for (id in listOf(3002, 3031, 3012, 3014, 8260, 3024, 3017, 9344, 9345, 8058, 2019, 3029)) {
            val body = try { Cam.cmd(id) } catch (e: Exception) { "failed: ${e.message}" }
            val clean = body.replace(Regex("\\s+"), " ")
                .replace(Regex("(?i)<(PASSPHRASE|PASSWORD)>[^<]*<"), "<$1>(hidden)<")
            r.append("\n[$id] ").append(clean.take(20000)).append('\n')
        }
        step("Settings") {
            val s = Cam.status()
            val known = Settings.groups.flatMap { it.items }.map { it.cmd }.toSet()
            "${s.size} values, ${s.keys.count { it in known }} shown in the app. Raw: " +
                s.entries.joinToString(" ") { "${it.key}=${it.value}" }
        }
        return r.toString()
    }

    fun share(c: Context, test: String) {
        val body = "Dashcam app test report (build ${Updater.current(c)})\n\n$test\n\nRecent camera log:\n${text()}"
        c.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "Dashcam app test report")
            .putExtra(Intent.EXTRA_TEXT, body), "Share test report"))
    }
}
