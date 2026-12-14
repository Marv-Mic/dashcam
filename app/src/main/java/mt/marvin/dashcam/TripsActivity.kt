package mt.marvin.dashcam

import android.annotation.SuppressLint
import android.app.Activity
import android.content.res.Configuration
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject

/** Map of every logged drive. The map itself needs internet (mobile data is fine, even next to the camera). */
class TripsActivity : Activity() {
    private var google: GoogleTrips? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        if (GoogleTrips.usable(this)) {
            try { google = GoogleTrips(this).also { it.create(saved) }; return }
            catch (e: Throwable) { Log.add("Google map failed, using the free map: $e"); google = null }
        }
        val web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.setBackgroundColor(getColor(R.color.bg))
        web.addJavascriptInterface(object {
            @JavascriptInterface fun data(): String = build()
        }, "Android")
        setContentView(web)
        // Loaded with a web address so map tile servers see a proper referrer (OpenStreetMap requires one).
        val html = assets.open("trips.html").bufferedReader().use { it.readText() }
        web.loadDataWithBaseURL("https://marv-mic.github.io/dashcam/", html, "text/html", "utf-8", null)
    }

    override fun onStart() { super.onStart(); google?.map?.onStart() }
    override fun onResume() { super.onResume(); google?.map?.onResume() }
    override fun onPause() { google?.map?.onPause(); super.onPause() }
    override fun onStop() { google?.map?.onStop(); super.onStop() }
    override fun onDestroy() { google?.map?.onDestroy(); super.onDestroy() }
    override fun onLowMemory() { super.onLowMemory(); google?.map?.onLowMemory() }

    private fun hex(id: Int) = String.format("#%06X", getColor(id) and 0xFFFFFF)

    private fun build(): String {
        val trips = JSONArray()
        for (t in Trips.trips(this)) {
            // Thin long drives so the map stays quick: at most ~400 points per trip.
            val step = maxOf(1, t.points.size / 400)
            val pts = JSONArray()
            t.points.filterIndexed { i, _ -> i % step == 0 || i == t.points.size - 1 }
                .forEach { pts.put(JSONArray().put(it.lat).put(it.lon)) }
            trips.put(JSONObject().put("start", t.start).put("end", t.end).put("km", t.km).put("max", t.maxKmh).put("p", pts))
        }
        val dark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val colors = JSONObject()
            .put("bg", hex(R.color.bg)).put("card", hex(R.color.card)).put("fg", hex(R.color.fg))
            .put("muted", hex(R.color.muted)).put("accent", hex(R.color.accent))
            .put("chip", hex(R.color.chip_on)).put("chipfg", hex(R.color.chip_on_fg))
        return JSONObject().put("costPerKm", Car.costPerKm(this)).put("progress", Trips.progress).put("trips", trips).put("dark", dark).put("colors", colors).toString()
    }
}
