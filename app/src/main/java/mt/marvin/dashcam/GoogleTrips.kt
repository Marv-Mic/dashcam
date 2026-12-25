package mt.marvin.dashcam

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.MapView
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.LatLngBounds
import com.google.android.gms.maps.model.MapStyleOptions
import com.google.android.gms.maps.model.Marker
import com.google.android.gms.maps.model.MarkerOptions
import com.google.android.gms.maps.model.PolylineOptions
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Trips on a Google map with shops, businesses and transit icons hidden.
 * Used only when a Maps key was built in and this month's map opens are well under a safety cap;
 * otherwise the Trips screen uses the free map.
 */
class GoogleTrips(private val a: Activity) {
    companion object {
        /** Maps SDK for Android is free, but stop anyway long before anything that could ever cost money. */
        private const val MONTHLY_CAP = 5000

        private fun key(c: Context) = try {
            c.packageManager.getApplicationInfo(c.packageName, PackageManager.GET_META_DATA)
                .metaData?.getString("com.google.android.geo.API_KEY").orEmpty()
        } catch (_: Exception) { "" }

        private fun month() = java.time.YearMonth.now().toString()

        fun usable(c: Context): Boolean {
            if (key(c).length < 20) return false
            val p = c.getSharedPreferences("maps", Context.MODE_PRIVATE)
            val used = if (p.getString("month", "") == month()) p.getInt("opens", 0) else 0
            if (used >= MONTHLY_CAP) return false
            p.edit().putString("month", month()).putInt("opens", used + 1).apply()
            return true
        }
    }

    var map: MapView? = null
    private var gmap: GoogleMap? = null
    private val trips = Trips.trips(a)
    private val ranges = listOf("Week" to 7, "Month" to 31, "Year" to 366, "All" to 1_000_000)
    private var range = 2
    private var sel = -1
    private val arrows = ArrayList<Marker>()
    private lateinit var chips: List<TextView>
    private lateinit var sum: TextView
    private lateinit var list: LinearLayout
    private fun dp(v: Number) = Ui.dp(a, v)
    private val dark get() = (a.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    fun create(saved: Bundle?) {
        val c = a
        val root = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        val top = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(20), dp(20), dp(10)) }
        top.addView(Ui.text(c, "Trips", 26f, bold = true))
        val row = Ui.row(c).apply { setPadding(0, dp(10), 0, 0) }
        chips = ranges.mapIndexed { i, r -> Ui.chip(c, r.first) { range = i; sel = -1; draw() }.also { row.addView(it, Ui.lp(WRAP_CONTENT, WRAP_CONTENT, end = dp(8))) } }
        top.addView(row)
        sum = Ui.text(c, "", 14f, R.color.muted).apply { setPadding(dp(2), dp(8), 0, 0) }
        top.addView(sum)
        root.addView(top)

        val mv = MapView(c)
        mv.onCreate(saved)
        map = mv
        root.addView(mv, Ui.lp(MATCH_PARENT, 0, 1.1f))
        list = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(24)) }
        root.addView(ScrollView(c).apply { addView(list) }, Ui.lp(MATCH_PARENT, 0, 1f))
        a.setContentView(root)

        mv.getMapAsync { g ->
            gmap = g
            g.setMapStyle(MapStyleOptions(style()))
            g.uiSettings.isMapToolbarEnabled = false
            g.uiSettings.isRotateGesturesEnabled = false
            g.setOnPolylineClickListener { pl -> sel = (pl.tag as? Int)?.let { if (it == sel) -1 else it } ?: -1; draw() }
            g.setOnCameraIdleListener { drawArrows() }
            g.setOnMarkerClickListener { true } // arrows aren't buttons
            draw()
        }
        draw()
    }

    /** Arrows on the selected trip, about as far apart on the screen at any zoom, and only where the map is looking. */
    private fun drawArrows() {
        val g = gmap ?: return
        arrows.forEach { it.remove() }
        arrows.clear()
        val t = shown().getOrNull(sel) ?: return
        val metresPerDp = 156543.03 * Math.cos(Math.toRadians(t.points.first().lat)) / Math.pow(2.0, g.cameraPosition.zoom.toDouble())
        val seen = g.projection.visibleRegion.latLngBounds
        val icon = BitmapDescriptorFactory.fromBitmap(Arrows.chevron(dp(20), a.getColor(R.color.on_accent), a.getColor(R.color.accent)))
        for (r in Arrows.place(t.points, maxOf(40.0, 64 * metresPerDp))) {
            val at = LatLng(r.lat, r.lon)
            if (!seen.contains(at)) continue
            g.addMarker(MarkerOptions().position(at).rotation(r.bearing).flat(true).anchor(0.5f, 0.5f).icon(icon).zIndex(2f))?.let { arrows += it }
        }
    }

    private fun addEnds(g: GoogleMap, t: Trips.Trip) {
        fun mark(p: Gps.Point, s: String, z: Float) {
            val icon = BitmapDescriptorFactory.fromBitmap(Arrows.letter(dp(24), s, a.getColor(R.color.accent), a.getColor(R.color.on_accent)))
            g.addMarker(MarkerOptions().position(LatLng(p.lat, p.lon)).anchor(0.5f, 0.5f).icon(icon).zIndex(z))
        }
        mark(t.points.first(), "A", 3f)
        mark(t.points.last(), "B", 4f)
    }

    private fun shown() = trips.filter { Instant.now().epochSecond - it.start < ranges[range].second * 86400L }

    private fun draw() {
        chips.forEachIndexed { i, t -> Ui.setOn(t, i == range) }
        val shown = shown()
        val km = shown.sumOf { it.km }
        val cost = Car.costPerKm(a)
        sum.text = if (shown.isEmpty()) "" else "${shown.size} trip${if (shown.size == 1) "" else "s"} · %.0f km · ≈ €%.2f".format(km, km * cost)

        list.removeAllViews()
        if (shown.isEmpty()) {
            list.addView(Ui.text(a, if (trips.isEmpty()) Trips.progress.ifEmpty { "No trips yet. Each time the app connects to the dashcam it logs the routes from your clips (just the GPS, no video)." } else "No trips in this period.", 15f, R.color.muted).apply { setPadding(dp(4), dp(16), dp(4), 0) })
        }
        val day = DateTimeFormatter.ofPattern("EEE d MMM"); val hm = DateTimeFormatter.ofPattern("HH:mm")
        shown.forEachIndexed { i, t ->
            val s = Instant.ofEpochSecond(t.start).atZone(ZoneId.systemDefault()); val e = Instant.ofEpochSecond(t.end).atZone(ZoneId.systemDefault())
            val card = LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                background = Ui.round(a, if (i == sel) R.color.chip_on else R.color.card, 18)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                setOnClickListener { sel = if (sel == i) -1 else i; draw() }
            }
            card.addView(Ui.text(a, "${s.format(day)}  ${s.format(hm)}–${e.format(hm)}", 15f, if (i == sel) R.color.chip_on_fg else R.color.fg, bold = true))
            card.addView(Ui.text(a, "%.1f km · max %.0f km/h · ≈ €%.2f".format(t.km, t.maxKmh, t.km * cost), 13f, if (i == sel) R.color.chip_on_fg else R.color.muted))
            list.addView(card, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) })
        }

        val g = gmap ?: return
        g.clear()
        arrows.clear()
        if (shown.isEmpty()) { g.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(35.9, 14.4), 10f)); return }
        val b = LatLngBounds.Builder()
        val accent = a.getColor(R.color.accent)
        val plain = if (dark) 0xFF8AB4F8.toInt() else 0xFF3D5F90.toInt()
        shown.forEachIndexed { i, t ->
            val on = i == sel
            val step = maxOf(1, t.points.size / 400)
            val pts = t.points.filterIndexed { k, _ -> k % step == 0 || k == t.points.size - 1 }.map { LatLng(it.lat, it.lon) }
            val color = if (on) accent else if (sel < 0) plain else (plain and 0x00FFFFFF) or 0x59000000
            g.addPolyline(PolylineOptions().addAll(pts).color(color).width(dp(if (on) 6 else 4).toFloat()).clickable(true).zIndex(if (on) 1f else 0f)).tag = i
            if (sel < 0 || on) pts.forEach { b.include(it) }
            if (on) addEnds(g, t)
        }
        drawArrows()
        map?.post { try { g.moveCamera(CameraUpdateFactory.newLatLngBounds(b.build(), dp(32))) } catch (_: Exception) {} }
    }

    /** Hides shops, businesses and transit icons; dark colours in dark mode. */
    private fun style(): String {
        val hide = """{"featureType":"poi","stylers":[{"visibility":"off"}]},{"featureType":"transit","stylers":[{"visibility":"off"}]},{"featureType":"road","elementType":"labels.icon","stylers":[{"visibility":"off"}]}"""
        val night = """{"elementType":"geometry","stylers":[{"color":"#242f3e"}]},{"elementType":"labels.text.fill","stylers":[{"color":"#9aa0a6"}]},{"elementType":"labels.text.stroke","stylers":[{"color":"#242f3e"}]},{"featureType":"road","elementType":"geometry","stylers":[{"color":"#38414e"}]},{"featureType":"road","elementType":"geometry.stroke","stylers":[{"color":"#212a37"}]},{"featureType":"road.highway","elementType":"geometry","stylers":[{"color":"#5f6670"}]},{"featureType":"water","elementType":"geometry","stylers":[{"color":"#17263c"}]},"""
        return "[" + (if (dark) night else "") + hide + "]"
    }
}
