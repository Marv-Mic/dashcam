package mt.marvin.dashcam

import android.app.Activity
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.ui.PlayerView
import kotlin.concurrent.thread

/** What the camera sees right now, over its own Wi-Fi (RTSP stream). Front, rear or both. */
class LiveActivity : Activity() {
    private var player: ExoPlayer? = null
    private lateinit var view: PlayerView
    private lateinit var msg: TextView
    private lateinit var chips: List<Pair<Int, TextView>>
    private var source = -1
    private var direct: RtspLive? = null
    private lateinit var surfaceView: android.view.SurfaceView
    @Volatile private var surface: android.view.Surface? = null
    private var gen = 0

    private fun dp(v: Number) = Ui.dp(this, v)

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        val c = this
        val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        view = PlayerView(c).apply { setBackgroundColor(Color.BLACK); useController = false }
        val frame = object : FrameLayout(c) {
            override fun onMeasure(w: Int, h: Int) {
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(w) * 9 / 16, MeasureSpec.EXACTLY))
            }
        }
        frame.setBackgroundColor(Color.BLACK)
        view.visibility = android.view.View.GONE
        frame.addView(view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        surfaceView = android.view.SurfaceView(c)
        surfaceView.holder.addCallback(object : android.view.SurfaceHolder.Callback {
            override fun surfaceCreated(h: android.view.SurfaceHolder) { surface = h.surface; if (pending) { pending = false; start() } }
            override fun surfaceChanged(h: android.view.SurfaceHolder, f: Int, w: Int, hh: Int) {}
            override fun surfaceDestroyed(h: android.view.SurfaceHolder) { surface = null; direct?.close(); direct = null }
        })
        frame.addView(surfaceView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        col.addView(frame)
        val body = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(16), dp(20), dp(24)) }
        body.addView(Ui.text(c, "Live", 22f, bold = true))
        val seg = Ui.row(c).apply { setPadding(0, dp(12), 0, 0) }
        // Camera's own "which picture to stream" setting (8202): 0 front, 2 rear, 5 all cameras.
        chips = listOf(0 to "Front", 2 to "Rear", 5 to "Both").map { (v, name) ->
            v to Ui.chip(c, name) { pick(v) }.also { seg.addView(it, Ui.lp(0, WRAP_CONTENT, 1f, dp(8))) }
        }
        body.addView(seg)
        msg = Ui.text(c, "Connecting to the camera…", 14f, R.color.muted).apply { setPadding(dp(4), dp(14), 0, 0) }
        body.addView(msg)
        col.addView(body)
        setContentView(col)
    }

    override fun onStart() {
        super.onStart()
        if (!Cam.connected) { msg.text = "Connect to the dashcam first."; return }
        Thumbs.paused = true
        Cam.bindForPlayback(this, true)
        thread {
            val cur = Cam.status()[8202] ?: 0
            runOnUiThread { source = cur; mark(); start() }
        }
    }

    override fun onStop() {
        super.onStop()
        player?.release(); player = null
        direct?.close(); direct = null
        gen++
        Cam.bindForPlayback(this, false)
        Thumbs.paused = false
    }

    private fun mark() = chips.forEach { (v, t) -> Ui.setOn(t, v == source || (source !in listOf(0, 2, 5) && v == 0)) }

    private fun pick(v: Int) {
        if (v == source) return
        source = v; mark()
        player?.release(); player = null
        direct?.close(); direct = null
        msg.text = "Switching…"
        thread {
            val ok = Cam.set(8202, v)
            Log.add("Live source $v: ${if (ok) "ok" else "not confirmed"}")
            runOnUiThread { start() }
        }
    }

    // Tried in order until one shows a picture: plain RTP over UDP first (what this camera's LIVE555
    // server is used to), then RTP inside the RTSP connection (TCP).
    private var attempt = 0
    private val modes = listOf("UDP", "TCP")

    private var pending = false

    private fun liveUrl(): String {
        val reply = try { Cam.cmd(2019) } catch (_: Exception) { "" }
        return Regex("rtsp://[^<\\s\"]+").find(reply)?.value?.replace(Regex("rtsp://[^/:]+"), "rtsp://${Cam.host}")
            ?: "rtsp://${Cam.host}/xxx.mov"
    }

    /** First our own direct player; if it shows nothing within 12 seconds, the standard player (UDP, then TCP). */
    private fun start() {
        val sf = surface ?: run { pending = true; return }
        val my = ++gen
        surfaceView.visibility = android.view.View.VISIBLE
        view.visibility = android.view.View.GONE
        thread {
            val url = liveUrl()
            Log.add("Live URL $url (direct player)")
            var shown = false
            var fellBack = false
            val fallback = {
                runOnUiThread {
                    if (my == gen && !shown && !fellBack) {
                        fellBack = true
                        direct?.close(); direct = null
                        surfaceView.visibility = android.view.View.GONE
                        view.visibility = android.view.View.VISIBLE
                        msg.text = "Trying another way…"
                        attempt = 0
                        startMode()
                    }
                }
            }
            runOnUiThread {
                if (my != gen) return@runOnUiThread
                direct = RtspLive(url, sf,
                    onFirstFrame = { shown = true; runOnUiThread { msg.text = "Live from the camera. Recording carries on as normal." } },
                    onFail = { fallback() }).also { it.start() }
                surfaceView.postDelayed({ if (!shown) { Log.add("Live (direct): no picture after 12 s"); fallback() } }, 12_000)
            }
        }
    }

    private fun startMode() {
        thread {
            // Ask the camera for its stream address; fall back to the usual Novatek one.
            val reply = try { Cam.cmd(2019) } catch (_: Exception) { "" }
            val url = Regex("rtsp://[^<\\s\"]+").find(reply)?.value?.replace(Regex("rtsp://[^/:]+"), "rtsp://${Cam.host}")
                ?: "rtsp://${Cam.host}/xxx.mov"
            Log.add("Live URL $url")
            runOnUiThread {
                val p = ExoPlayer.Builder(this).build()
                player?.release()
                player = p
                view.player = p
                p.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == Player.STATE_READY) {
                            Log.add("Live playing over ${modes[attempt]}")
                            msg.text = "Live from the camera. Recording carries on as normal."
                        }
                    }
                    override fun onPlayerError(e: PlaybackException) {
                        var cause: Throwable? = e.cause; val chain = StringBuilder()
                        while (cause != null && chain.length < 600) { chain.append(" <- ").append(cause.javaClass.simpleName).append(": ").append(cause.message); cause = cause.cause }
                        Log.add("Live failed over ${modes[attempt]}: ${e.errorCodeName}$chain")
                        if (attempt + 1 < modes.size) {
                            attempt++
                            msg.text = "Trying another way…"
                            startMode()
                        } else msg.text = "The live picture didn't start. Run the test in Settings and send me the report."
                    }
                })
                Log.add("Live: trying ${modes[attempt]}")
                p.setMediaSource(RtspMediaSource.Factory().setForceUseRtpTcp(modes[attempt] == "TCP").setTimeoutMs(6000)
                    .createMediaSource(MediaItem.fromUri(Uri.parse(url))))
                p.prepare()
                p.playWhenReady = true
            }
        }
    }
}
