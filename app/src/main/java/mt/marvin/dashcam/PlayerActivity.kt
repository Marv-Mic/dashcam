package mt.marvin.dashcam

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import java.time.format.DateTimeFormatter
import kotlin.concurrent.thread

/** Plays one capture straight off the camera, front or rear, with Save and Delete. */
class PlayerActivity : Activity() {
    private var player: ExoPlayer? = null
    private lateinit var view: PlayerView
    private lateinit var cap: Capture
    private lateinit var lensChips: List<Pair<Char, TextView>>
    private lateinit var saveBtn: TextView
    private lateinit var msg: TextView
    private lateinit var gpsLine: TextView
    private var lens = 'F'

    private fun dp(v: Number) = Ui.dp(this, v)

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        cap = MainActivity.find(intent.getStringExtra("key")) ?: run { finish(); return }
        lens = cap.front.lens
        val c = this
        val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }

        view = PlayerView(c).apply { setBackgroundColor(Color.BLACK) }
        val frame = object : FrameLayout(c) {
            override fun onMeasure(w: Int, h: Int) {
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(w) * 9 / 16, MeasureSpec.EXACTLY))
            }
        }
        frame.addView(view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        col.addView(frame)

        val body = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(32))
        }
        if (cap.files.size > 1) {
            val seg = Ui.row(c)
            lensChips = cap.files.keys.map { l ->
                val name = when (l) { 'F' -> "Front"; 'R' -> "Rear"; 'I' -> "Inside"; 'T' -> "Zoom"; else -> l.toString() }
                l to Ui.chip(c, name) { play(l) }.also { seg.addView(it, Ui.lp(0, WRAP_CONTENT, 1f, dp(8))) }
            }
            body.addView(seg)
        } else lensChips = emptyList()

        val day = cap.time.format(DateTimeFormatter.ofPattern("EEE d MMM, HH:mm"))
        body.addView(Ui.text(c, day, 20f, bold = true).apply { setPadding(dp(4), dp(16), 0, 0) })
        val kinds = listOfNotNull(if (cap.locked) "Locked" else null, if (cap.parking) "Parking" else null).joinToString(" · ")
        body.addView(Ui.text(c, listOf(kinds, "${cap.size shr 20} MB").filter { it.isNotEmpty() }.joinToString(" · "), 14f, R.color.muted)
            .apply { setPadding(dp(4), dp(4), 0, dp(8)) })

        val pts = Trips.forClip(c, cap.front)
        gpsLine = Ui.text(c, if (pts.isNotEmpty()) speedText(pts) else "", 14f).apply { setPadding(dp(4), 0, 0, dp(4)) }
        body.addView(gpsLine)

        saveBtn = Ui.button(c, "", primary = true) { save() }
        body.addView(saveBtn, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
        body.addView(Ui.button(c, "Show on map") { showMap() }, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        body.addView(Ui.button(c, "Delete from camera") { confirmDelete() }, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        msg = Ui.text(c, if (cap.files.values.any { SaveService.keeps(this, it) }) "Keep saves the originals to your gallery now, and a small copy to your PC page on Wi-Fi." else if (Drive.on(this)) "Saved clips go to your gallery, then move to Google Drive on Wi-Fi." else "Saved clips go to the Dashcam album in your gallery.", 13f, R.color.muted).apply { setPadding(dp(4), dp(14), 0, 0) }
        body.addView(msg)
        col.addView(body)
        setContentView(ScrollView(c).apply { addView(col) })
        renderSave()
    }

    override fun onStart() {
        super.onStart()
        Thumbs.paused = true // keep the camera free for the video
        Cam.bindForPlayback(this, true)
        player = ExoPlayer.Builder(this).build().also {
            view.player = it
            it.addListener(object : Player.Listener {
                override fun onPlayerError(e: PlaybackException) {
                    Log.add("Playback failed: ${e.errorCodeName} ${e.message}")
                    msg.text = "Couldn't play this clip from the camera. You can still save it."
                }
            })
        }
        play(lens)
    }

    override fun onStop() {
        super.onStop()
        player?.release()
        player = null
        Cam.bindForPlayback(this, false)
        Thumbs.paused = false
    }

    private fun play(l: Char) {
        lens = l
        lensChips.forEach { (k, chip) -> Ui.setOn(chip, k == l) }
        val clip = cap.files[l] ?: return
        val p = player ?: return
        p.setMediaItem(MediaItem.fromUri(Cam.url(clip.path)))
        p.prepare()
        p.playWhenReady = true
    }

    private fun speedText(pts: List<Gps.Point>) =
        "Speed ${pts.first().kmh.toInt()} km/h at the start · top ${pts.maxOf { it.kmh }.toInt()} km/h"

    /** Opens Google Maps where the clip started. Reads the clip's GPS from the camera if it isn't logged yet. */
    private fun showMap() {
        val logged = Trips.forClip(this, cap.front)
        if (logged.isNotEmpty()) { openMap(logged.first()); return }
        if (!Cam.connected) { msg.text = "No location saved for this clip yet."; return }
        player?.pause()
        gpsLine.text = "Reading the location from the camera…"
        thread {
            val pts = Gps.read(cap.front.path, every = 10)
            runOnUiThread {
                if (pts.isNullOrEmpty()) gpsLine.text = "This clip has no GPS position."
                else { gpsLine.text = speedText(pts); openMap(pts.first()) }
            }
        }
    }

    private fun openMap(p: Gps.Point) {
        val label = Uri.encode("Clip " + cap.time.format(DateTimeFormatter.ofPattern("d MMM HH:mm")))
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:${p.lat},${p.lon}?q=${p.lat},${p.lon}($label)"))) }
        catch (_: Exception) { msg.text = "No maps app found." }
    }

    private fun renderSave() {
        val all = cap.files.values
        val keep = all.any { SaveService.keeps(this, it) }
        saveBtn.text = when {
            all.all { Saved.has(this, it.name) } -> if (keep) "✓ Kept, in your gallery" else if (Drive.on(this)) "✓ Saved" else "✓ In your gallery"
            all.any { SaveService.queued(it.name) } -> "Saving…"
            keep -> if (all.size > 1) "Keep (front and rear)" else "Keep"
            all.size > 1 -> "Save both to gallery"
            else -> "Save to gallery"
        }
    }

    private fun save() {
        if (cap.files.values.all { Saved.has(this, it.name) }) return
        player?.pause() // the camera serves one download at a time
        SaveService.save(this, cap.files.values.toList())
        saveBtn.text = "Saving…"
        msg.text = "Saving in the background. You can go back to the list." + if (cap.files.values.any { SaveService.keeps(this, it) }) " If the connection drops, it finishes at the start of your next drive." else ""
    }

    private fun confirmDelete() {
        AlertDialog.Builder(this)
            .setTitle("Delete from camera?")
            .setMessage(if (cap.files.values.all { Saved.has(this, it.name) }) "It's already saved." else "This clip isn't saved to your phone. It will be gone for good.")
            .setPositiveButton("Delete") { _, _ -> delete() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun delete() {
        player?.stop()
        thread {
            val results = cap.files.values.map { Cam.delete(it.path) }
            runOnUiThread {
                if (results.all { it }) {
                    MainActivity.captures = MainActivity.captures.filter { it !== cap }
                    Ui.toast(this, "Deleted from the camera")
                    finish()
                } else {
                    msg.text = if (cap.locked) "The camera wouldn't delete this locked clip." else "The camera wouldn't delete this clip."
                }
            }
        }
    }
}
