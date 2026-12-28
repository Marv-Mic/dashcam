package mt.marvin.dashcam

import android.content.Context
import android.content.Intent
import android.os.Build
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** A short record of what the camera said, so a problem in the car can be shared and fixed later. */
object Log {
    private val lines = ArrayDeque<String>()
    private val fmt = DateTimeFormatter.ofPattern("d MMM HH:mm:ss")

    private var file: java.io.File? = null

    /** Keeps the record on the phone, so what happened during a drive is still there after Android closes the app. */
    @Synchronized fun open(c: Context) {
        val f = java.io.File(c.filesDir, "log.txt")
        try {
            if (f.exists()) lines.addAll(f.readLines().takeLast(200))
            f.writeText(lines.joinToString("") { "$it\n" })
        } catch (_: Exception) {}
        file = f
    }

    /** When the car's Bluetooth connected (1) or disconnected (0), from the log kept on the phone. */
    @Synchronized fun bluetooth(c: android.content.Context): List<Pair<Long, Int>> {
        val f = java.io.File(c.filesDir, "log.txt")
        if (!f.exists()) return emptyList()
        val now = LocalDateTime.now(); val dated = DateTimeFormatter.ofPattern("yyyy d MMM HH:mm:ss")
        return f.readLines().filter { "Car Bluetooth " in it }.mapNotNull { l ->
            try {
                var t = LocalDateTime.parse("${now.year} " + l.substringBefore(" Car Bluetooth"), dated)
                if (t > now) t = t.minusYears(1)
                t.atZone(java.time.ZoneId.systemDefault()).toEpochSecond() to (if ("disconnected" in l) 0 else 1)
            } catch (_: Exception) { null }
        }
    }

    @Synchronized fun add(s: String) {
        // The same thing over and over is written once, then counted.
        if (s == last) { repeats++; return }
        if (repeats > 0) put("(the line above happened $repeats more times)")
        last = s; repeats = 0
        put(s)
    }

    private var last = ""
    private var repeats = 0

    private fun put(s: String) {
        val line = hide("${LocalDateTime.now().format(fmt)} $s".replace('\n', ' '))
        lines.addLast(line)
        while (lines.size > 300) lines.removeFirst()
        try { file?.appendText("$line\n") } catch (_: Exception) {}
    }

    /** For the report: without the Wi-Fi password, and without routine answers and per-clip lines unless [full]. */
    @Synchronized fun text(full: Boolean = false) = lines
        .filter { full || !(ROUTINE.containsMatchIn(it)) }
        .joinToString("\n") { hide(it) }

    private val ROUTINE = Regex("GET \\S+ -> 200|positions kept$|Frame thumbnail .*: ok|: not a picture")

    /** Calls each part of the camera interface and writes down what came back. */
    fun runTest(full: Boolean = false): String {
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
        step("Battery voltage") {
            val raw = Cam.cmd(9344)
            Battery.parse(raw)?.let { "%.2f V".format(it) } ?: "couldn't read it from: ${raw.replace(Regex("\\s+"), " ")}"
        }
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
        if (full) r.append("\nFULL CAMERA DUMP\n")
        val known = Settings.groups.flatMap { it.items }.associateBy { it.cmd }
        val values = try { Cam.status() } catch (_: Exception) { emptyMap() }
        val unknown = values.keys.filter { it !in known && it !in Settings.NOT_SETTINGS }.sorted()
        Settings.groups.first { it.items.any { i -> i.cmd == 8205 } }.let { g ->
            r.append("Parking settings: ").append(g.items.filter { it.cmd in values }.joinToString("; ") { i ->
                "${i.name}=${i.options.firstOrNull { o -> o.first == values[i.cmd] }?.second ?: values[i.cmd]}" }).append('\n')
        }
        r.append("In the app: ${values.keys.count { it in known }}. Not mapped yet: ${unknown.joinToString(" ") { "$it=${values[it]}" }}\n")
        if (full) {
        fun section(title: String, max: Int = 6000, f: () -> String) {
            val body = try { f() } catch (e: Exception) { "failed: ${e.javaClass.simpleName} ${e.message}" }
            r.append("\n[$title] ").append(hide(body.replace(Regex("[ \\t\\r\\n]+"), " ")).take(max)).append('\n')
        }
        // Read-only queries only (never format/reset/delete/reboot). 3002 = supported commands, 3031 = the camera's own menu.
        for ((id, max) in listOf(3002 to 20000, 3031 to 40000, 3012 to 2000, 3014 to 8000, 8260 to 2000, 3024 to 2000,
                3017 to 2000, 9326 to 2000, 9344 to 2000, 9345 to 2000, 9346 to 2000, 8058 to 4000, 2016 to 2000,
                2019 to 2000, 3016 to 2000, 3019 to 2000, 8228 to 2000, 8252 to 2000, 9228 to 2000, 9350 to 4000, 3029 to 2000)) {
            section("cmd $id", max) { Cam.cmd(id) }
        }

        // Files: every folder the camera serves, and a summary of what's in them.
        for (dir in listOf("/", "/DCIM", "/DCIM/Movie", "/DCIM/Movie/Parking", "/DCIM/Movie/RO", "/DCIM/Photo", "/DCIM/Movie/Thumb")) {
            section("folder $dir", 1500) {
                val html = Cam.get(dir, 30000)
                val links = Regex("<a href=\"([^\"]+)\"").findAll(html).map { it.groupValues[1] }.toList()
                "${links.size} entries: " + links.take(12).joinToString(" ") + if (links.size > 12) " …" else ""
            }
        }
        section("file list summary", 4000) {
            val xml = Cam.get("/?custom=1&cmd=3015&par=1", 30000)
            val files = Regex("<File>(.*?)</File>", RegexOption.DOT_MATCHES_ALL).findAll(xml).map { it.groupValues[1] }.toList()
            val byFolder = files.groupBy { (Cam.tag(it, "FPATH") ?: "").substringBeforeLast('\\') }
            val attrs = files.groupingBy { Cam.tag(it, "ATTR") }.eachCount()
            val ext = files.groupingBy { (Cam.tag(it, "NAME") ?: "").substringAfterLast('.') }.eachCount()
            "${files.size} files. Folders: " + byFolder.entries.joinToString("; ") { (k, v) ->
                "$k=${v.size} (${v.sumOf { f -> Cam.tag(f, "SIZE")?.toLongOrNull() ?: 0 } shr 20} MB)" } +
                ". ATTR: $attrs. Types: $ext. Oldest: ${files.mapNotNull { Cam.tag(it, "NAME") }.minOrNull()}, newest: ${files.mapNotNull { Cam.tag(it, "NAME") }.maxOrNull()}" +
                ". Example entry: " + (files.firstOrNull() ?: "")
        }

        // One finished clip per lens: what's inside the file.
        val finished = clips.sortedBy { it.time }.dropLast(2)
        for (lens in listOf('F', 'R')) {
            val c = finished.lastOrNull { it.lens == lens } ?: continue
            section("clip ${c.name} video") { Frame.meta(c) }
            section("clip ${c.name} boxes", 3000) {
                val head = Gps.range(c.path, 0, 65535) ?: return@section "no data"
                Gps.boxes(head) + if (lens == 'F') " | gps records: ${Gps.gpsTable(head)?.size}" else ""
            }
        }
        finished.lastOrNull { it.lens == 'F' }?.let { c ->
            section("clip ${c.name} first GPS record (hex)", 3000) {
                val head = Gps.range(c.path, 0, 65535) ?: return@section "no data"
                val t = Gps.gpsTable(head)?.firstOrNull() ?: return@section "no gps index"
                (Gps.range(c.path, t.first, t.first + t.second - 1) ?: ByteArray(0)).joinToString("") { "%02x".format(it) }
            }
        }

        // Live stream: what the RTSP server says it sends.
        section("live stream", 4000) {
            val reply = Cam.cmd(2019)
            val url = Regex("rtsp://[^<\\s\"]+").find(reply)?.value?.replace(Regex("rtsp://[^/:]+"), "rtsp://${Cam.host}")
                ?: "rtsp://${Cam.host}/xxx.mov"
            val sock = Cam.network!!.socketFactory.createSocket(Cam.host, 554)
            sock.soTimeout = 4000
            sock.use {
                it.getOutputStream().write("DESCRIBE $url RTSP/1.0\r\nCSeq: 2\r\nAccept: application/sdp\r\n\r\n".toByteArray())
                val buf = ByteArray(8192); val n = it.getInputStream().read(buf)
                "$url -> " + String(buf, 0, maxOf(n, 0))
            }
        }
        section("mjpeg port 8192", 300) {
            val s2 = Cam.network!!.socketFactory.createSocket()
            s2.connect(java.net.InetSocketAddress(Cam.host, 8192), 2000)
            s2.close(); "open"
        }
        }

        step("Settings") {
            val s = Cam.status()
            val known = Settings.groups.flatMap { it.items }.map { it.cmd }.toSet()
            "${s.size} values, ${s.keys.count { it in known }} shown in the app" +
                if (full) ". Raw: " + s.entries.joinToString(" ") { "${it.key}=${it.value}" } else ""
        }
        return r.toString()
    }

    private fun hide(s: String) = s.replace(Regex("(?i)<(PASSPHRASE|PASSWORD|PASSWD|PWD)>[^<]*"), "<$1>(hidden)")

    fun share(c: Context, test: String) {
        val body = "Mazda 2 app test report (build ${Updater.current(c)})\n\n$test\n\nRecent camera log:\n${text()}"
        c.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "Mazda 2 app test report")
            .putExtra(Intent.EXTRA_TEXT, body), "Share test report"))
    }
}
