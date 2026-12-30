package mt.marvin.dashcam

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.RemoteViews

/** Where did I park: the car's last known GPS position, from the camera's live fix or the newest clip. */
object Park {
    private fun p(c: Context) = c.getSharedPreferences("park", Context.MODE_PRIVATE)

    class Spot(val lat: Double, val lon: Double, val epoch: Long)

    fun get(c: Context): Spot? {
        val pr = p(c)
        if (!pr.contains("lat")) return null
        return Spot(pr.getFloat("lat", 0f).toDouble(), pr.getFloat("lon", 0f).toDouble(), pr.getLong("t", 0))
    }

    @Synchronized fun update(c: Context, pt: Gps.Point) = save(c, pt.lat, pt.lon, pt.epoch)

    @Synchronized fun save(c: Context, lat: Double, lon: Double, epoch: Long) {
        if (lat == 0.0 && lon == 0.0) return
        // A camera clock that runs ahead must not block the real parking spot, neither as the new one nor as the old one.
        val now = System.currentTimeMillis() / 1000
        if (epoch > now + 120) return
        val cur = get(c)
        if (cur != null && cur.epoch > epoch && cur.epoch <= now + 120) return
        p(c).edit().putFloat("lat", lat.toFloat()).putFloat("lon", lon.toFloat()).putLong("t", epoch).apply()
        ParkWidget.refresh(c)
    }

    /** The camera's own GPS right now (cmd 8058). Called when the app connects. */
    fun fromCamera(c: Context) {
        try {
            val r = Cam.cmd(8058)
            val lat = Cam.tag(r, "lat")?.toDoubleOrNull() ?: return
            val lon = Cam.tag(r, "lng")?.toDoubleOrNull() ?: return
            val t = Cam.tag(r, "timestamp")?.toLongOrNull() ?: (System.currentTimeMillis() / 1000)
            // The camera's timestamp follows its own clock; never let it claim to be in the future.
            save(c, lat, lon, minOf(t, System.currentTimeMillis() / 1000))
        } catch (_: Exception) {}
    }

    /** Where the car is right now, timed by the phone's clock; null without a GPS fix. */
    fun here(): Gps.Point? {
        val r = Cam.get("/?custom=1&cmd=8058", 5000, quiet = true)
        val lat = Cam.tag(r, "lat")?.toDoubleOrNull() ?: return null
        val lon = Cam.tag(r, "lng")?.toDoubleOrNull() ?: return null
        if (lat == 0.0 && lon == 0.0) return null
        return Gps.Point(System.currentTimeMillis() / 1000, lat, lon, 0f)
    }

    private fun pin(s: Spot) = Intent(Intent.ACTION_VIEW, Uri.parse("geo:${s.lat},${s.lon}?q=${s.lat},${s.lon}(My%20car)")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Shows the car on the map, without directions, in Google Maps (or any maps app). */
    fun show(c: Context): Boolean {
        val s = get(c) ?: return false
        return try { c.startActivity(pin(s).setPackage("com.google.android.apps.maps")); true } catch (_: Exception) {
            try { c.startActivity(pin(s)); true } catch (_: Exception) { false }
        }
    }

    /** Opens walking directions to the car in Google Maps (or any maps app). */
    fun directions(c: Context): Boolean {
        val s = get(c) ?: return false
        val nav = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${s.lat},${s.lon}&mode=w")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try { c.startActivity(nav); true } catch (_: Exception) {
            try { c.startActivity(pin(s)); true } catch (_: Exception) { false }
        }
    }
}

/** 1x1 round widget: tap to see on the map where the car is parked. */
class ParkWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, mgr: AppWidgetManager, ids: IntArray) = refresh(c)

    companion object {
        fun refresh(c: Context) {
            val mgr = AppWidgetManager.getInstance(c)
            val ids = mgr.getAppWidgetIds(ComponentName(c, ParkWidget::class.java))
            if (ids.isEmpty()) return
            val v = RemoteViews(c.packageName, R.layout.park_widget)
            val go = Intent(c, ParkActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            v.setOnClickPendingIntent(R.id.root, PendingIntent.getActivity(c, 3, go,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            mgr.updateAppWidget(ids, v)
        }
    }
}

/** Invisible hop so the widget can open the map (or say there's no spot yet). */
class ParkActivity : android.app.Activity() {
    override fun onCreate(saved: android.os.Bundle?) {
        super.onCreate(saved)
        if (!Park.show(this)) Ui.toast(this, "No parking spot yet. Open the Dashcam app in the car once.")
        finish()
    }
}
