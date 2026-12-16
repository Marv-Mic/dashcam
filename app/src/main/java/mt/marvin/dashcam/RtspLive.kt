package mt.marvin.dashcam

import android.media.MediaCodec
import android.media.MediaFormat
import android.util.Base64
import android.view.Surface
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI

/**
 * A small, direct live-view player for the dashcam's LIVE555 server: RTSP with the video sent inside the same
 * TCP connection (no UDP), H.264 unpacked from RTP and decoded straight onto the screen. Every step is logged
 * so a test report shows exactly where it stops.
 */
class RtspLive(private val url: String, private val surface: Surface, private val onFirstFrame: () -> Unit, private val onFail: (String) -> Unit) {
    @Volatile private var stop = false
    private var socket: Socket? = null
    private var codec: MediaCodec? = null
    private var cseq = 1
    private var session: String? = null
    private lateinit var out: OutputStream
    private lateinit var input: DataInputStream

    fun start() = Thread { run() }.apply { name = "rtsp"; start() }

    fun close() {
        stop = true
        try { session?.let { send("TEARDOWN", url, listOf("Session: $it"), expect = false) } } catch (_: Exception) {}
        try { socket?.close() } catch (_: Exception) {}
    }

    private fun run() {
        try {
            val u = URI(url)
            val s = Cam.network?.socketFactory?.createSocket() ?: Socket()
            socket = s
            s.connect(InetSocketAddress(u.host, if (u.port > 0) u.port else 554), 5000)
            s.soTimeout = 8000
            s.tcpNoDelay = true
            out = s.getOutputStream(); input = DataInputStream(s.getInputStream().buffered(64 * 1024))
            Log.add("Live: connected to ${u.host}")

            val (_, describeHead, sdp) = send("DESCRIBE", url, listOf("Accept: application/sdp"))
            val base = header(describeHead, "Content-Base") ?: header(describeHead, "Content-Location") ?: url
            val video = sdp.substringAfter("m=video", "")
            if (video.isEmpty()) throw IllegalStateException("no video in the stream description")
            val control = Regex("a=control:(\\S+)").find(video)?.groupValues?.get(1) ?: ""
            val track = when {
                control.startsWith("rtsp://") -> control
                control.isEmpty() || control == "*" -> base
                else -> base.trimEnd('/') + "/" + control
            }
            val sprop = Regex("sprop-parameter-sets=([^;\\s]+)").find(video)?.groupValues?.get(1)
            Log.add("Live: stream track $track, settings ${if (sprop != null) "found" else "missing"}")

            val (_, setupHead, _) = send("SETUP", track, listOf("Transport: RTP/AVP/TCP;unicast;interleaved=0-1"))
            session = header(setupHead, "Session")?.substringBefore(';')?.trim() ?: throw IllegalStateException("camera gave no session")
            Log.add("Live: set up, transport ${header(setupHead, "Transport")}")
            send("PLAY", base, listOf("Session: $session", "Range: npt=0.000-"))
            Log.add("Live: playing, waiting for video")

            val sps = sprop?.split(',')?.getOrNull(0)?.let { Base64.decode(it, Base64.DEFAULT) }
            val pps = sprop?.split(',')?.getOrNull(1)?.let { Base64.decode(it, Base64.DEFAULT) }
            receive(sps, pps)
        } catch (e: Exception) {
            if (!stop) { Log.add("Live (direct) failed: $e"); onFail(e.message ?: e.toString()) }
        } finally {
            try { codec?.stop(); codec?.release() } catch (_: Exception) {}
            try { socket?.close() } catch (_: Exception) {}
        }
    }

    // ------------------------------------------------------------------ RTSP messages

    private fun header(head: String, name: String) =
        head.lineSequence().firstOrNull { it.startsWith("$name:", ignoreCase = true) }?.substringAfter(':')?.trim()

    @Synchronized
    private fun send(method: String, target: String, extra: List<String>, expect: Boolean = true): Triple<Int, String, String> {
        val req = StringBuilder("$method $target RTSP/1.0\r\nCSeq: ${cseq++}\r\nUser-Agent: Mazda2\r\n")
        extra.forEach { req.append(it).append("\r\n") }
        req.append("\r\n")
        out.write(req.toString().toByteArray()); out.flush()
        if (!expect) return Triple(0, "", "")
        val (code, head, body) = readResponse()
        Log.add("Live: $method -> $code")
        if (code != 200) throw IllegalStateException("$method answered $code")
        return Triple(code, head, body)
    }

    /** Reads one RTSP response, skipping any video packets that arrive first. */
    private fun readResponse(): Triple<Int, String, String> {
        while (true) {
            val b = input.readUnsignedByte()
            if (b == '$'.code) { input.readUnsignedByte(); val n = input.readUnsignedShort(); input.skipBytes(n); continue }
            val line = StringBuilder().append(b.toChar())
            val head = StringBuilder()
            while (true) {
                val ch = input.readUnsignedByte()
                if (ch == '\n'.code) {
                    val l = line.toString().trimEnd('\r')
                    if (l.isEmpty()) break
                    head.append(l).append('\n'); line.setLength(0)
                } else line.append(ch.toChar())
            }
            val h = head.toString()
            val code = h.lineSequence().first().split(' ').getOrNull(1)?.toIntOrNull() ?: 0
            val len = header(h, "Content-Length")?.toIntOrNull() ?: 0
            val body = ByteArray(len).also { input.readFully(it) }
            return Triple(code, h, String(body))
        }
    }

    // ------------------------------------------------------------------ video

    private val start = byteArrayOf(0, 0, 0, 1)

    private fun receive(sps0: ByteArray?, pps0: ByteArray?) {
        var sps = sps0; var pps = pps0
        val frame = ByteArrayOutputStream()
        val fu = ByteArrayOutputStream()
        var frameTs = -1L
        var lastKeepAlive = System.currentTimeMillis()
        var packets = 0
        var shown = false
        val info = MediaCodec.BufferInfo()

        fun startCodec() {
            val f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1920, 1080)
            f.setByteBuffer("csd-0", java.nio.ByteBuffer.wrap(start + sps!!))
            f.setByteBuffer("csd-1", java.nio.ByteBuffer.wrap(start + pps!!))
            codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply { configure(f, surface, null, 0); start() }
            Log.add("Live: decoder started")
        }

        fun nal(n: ByteArray) {
            when (n[0].toInt() and 0x1f) {
                7 -> sps = n
                8 -> pps = n
            }
            frame.write(start); frame.write(n)
        }

        fun flushFrame(ts: Long) {
            if (frame.size() == 0) return
            if (codec == null && sps != null && pps != null) startCodec()
            val c = codec ?: run { frame.reset(); return }
            val i = c.dequeueInputBuffer(10_000)
            if (i >= 0) {
                val buf = c.getInputBuffer(i)!!
                buf.clear()
                val bytes = frame.toByteArray()
                if (bytes.size <= buf.capacity()) { buf.put(bytes); c.queueInputBuffer(i, 0, bytes.size, ts * 1000 / 90, 0) }
                else c.queueInputBuffer(i, 0, 0, 0, 0)
            }
            frame.reset()
            while (true) {
                val o = c.dequeueOutputBuffer(info, 0)
                if (o >= 0) {
                    c.releaseOutputBuffer(o, true)
                    if (!shown) { shown = true; Log.add("Live: first picture after $packets packets"); onFirstFrame() }
                } else if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    Log.add("Live: picture ${c.outputFormat.getInteger(MediaFormat.KEY_WIDTH)}x${c.outputFormat.getInteger(MediaFormat.KEY_HEIGHT)}")
                } else break
            }
        }

        while (!stop) {
            if (System.currentTimeMillis() - lastKeepAlive > 20_000) {
                lastKeepAlive = System.currentTimeMillis()
                session?.let { s -> Thread { try { send("GET_PARAMETER", url, listOf("Session: $s"), expect = false) } catch (_: Exception) {} }.start() }
            }
            val b = input.readUnsignedByte()
            if (b != '$'.code) {
                // An RTSP reply (to the keep-alive) in between video packets: read its header and body, then carry on.
                var nl = 0
                var len = 0
                val line = StringBuilder().append(b.toChar())
                while (nl < 2) {
                    val ch = input.readUnsignedByte()
                    if (ch == '\n'.code) {
                        val l = line.toString().trimEnd('\r')
                        if (l.startsWith("Content-Length:", true)) len = l.substringAfter(':').trim().toIntOrNull() ?: 0
                        nl = if (l.isEmpty()) 2 else 0
                        line.setLength(0)
                    } else if (ch != '\r'.code) line.append(ch.toChar())
                }
                input.skipBytes(len)
                continue
            }
            val channel = input.readUnsignedByte()
            val n = input.readUnsignedShort()
            val p = ByteArray(n); input.readFully(p)
            if (channel != 0 || n < 12) continue
            packets++
            if (packets == 1) Log.add("Live: video arriving")
            val cc = p[0].toInt() and 0x0f
            val ext = (p[0].toInt() and 0x10) != 0
            val marker = (p[1].toInt() and 0x80) != 0
            val ts = ((p[4].toLong() and 0xff) shl 24) or ((p[5].toLong() and 0xff) shl 16) or ((p[6].toLong() and 0xff) shl 8) or (p[7].toLong() and 0xff)
            var off = 12 + cc * 4
            if (ext && off + 4 <= n) off += 4 + (((p[off + 2].toInt() and 0xff) shl 8) or (p[off + 3].toInt() and 0xff)) * 4
            if (off >= n) continue
            if (frameTs >= 0 && ts != frameTs) flushFrame(frameTs)
            frameTs = ts
            val type = p[off].toInt() and 0x1f
            when (type) {
                in 1..23 -> nal(p.copyOfRange(off, n))
                24 -> { // STAP-A: several small NAL units in one packet
                    var q = off + 1
                    while (q + 2 <= n) {
                        val len = ((p[q].toInt() and 0xff) shl 8) or (p[q + 1].toInt() and 0xff)
                        q += 2
                        if (q + len > n) break
                        nal(p.copyOfRange(q, q + len)); q += len
                    }
                }
                28 -> { // FU-A: one NAL unit split over several packets
                    if (off + 2 > n) continue
                    val fuh = p[off + 1].toInt()
                    if (fuh and 0x80 != 0) { fu.reset(); fu.write((p[off].toInt() and 0xe0) or (fuh and 0x1f)) }
                    if (fu.size() > 0) fu.write(p, off + 2, n - off - 2)
                    if (fuh and 0x40 != 0 && fu.size() > 0) { nal(fu.toByteArray()); fu.reset() }
                }
            }
            if (marker) { flushFrame(ts); frameTs = -1 }
        }
    }
}
