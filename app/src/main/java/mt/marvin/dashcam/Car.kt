package mt.marvin.dashcam

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** The car itself: fill-ups, measured fuel use and running costs per km. */
object Car {
    const val NAME = "Mazda 2"

    // Until there are two full fill-ups: a typical petrol Mazda 2 and Malta's fixed pump price (Nov 2026).
    const val DEFAULT_L_PER_100 = 5.5
    const val DEFAULT_EUR_PER_L = 1.34

    class Fill(val time: Long, val odo: Int, val litres: Double, val euros: Double, val full: Boolean)

    private fun p(c: Context) = c.getSharedPreferences("car", Context.MODE_PRIVATE)

    /** Typed in once and kept on this phone only: never in the code or the backup. */
    fun plate(c: Context): String = p(c).getString("plate", "") ?: ""

    /** Asks for the number plate, then calls done. */
    fun askPlate(a: android.app.Activity, done: () -> Unit) {
        val box = android.widget.EditText(a).apply {
            setText(plate(a)); setSingleLine(); hint = "ABC 123"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            filters = arrayOf(android.text.InputFilter.LengthFilter(12))
        }
        val pad = (20 * a.resources.displayMetrics.density).toInt()
        val frame = android.widget.FrameLayout(a).apply { setPadding(pad, 0, pad, 0); addView(box) }
        android.app.AlertDialog.Builder(a).setTitle("Your number plate")
            .setMessage("Shown at the top of the app. It stays on this phone.")
            .setView(frame).setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                p(a).edit().putString("plate", box.text.toString().trim().uppercase()).apply()
                done()
            }.show()
    }

    fun fills(c: Context): List<Fill> {
        val a = JSONArray(p(c).getString("fills", "[]"))
        return (0 until a.length()).map { a.getJSONObject(it) }.map {
            Fill(it.getLong("t"), it.getInt("odo"), it.getDouble("l"), it.getDouble("eur"), it.optBoolean("full", true))
        }.sortedBy { it.odo }
    }

    private fun store(c: Context, list: List<Fill>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("t", it.time).put("odo", it.odo).put("l", it.litres).put("eur", it.euros).put("full", it.full)) }
        p(c).edit().putString("fills", a.toString()).apply()
    }

    fun add(c: Context, f: Fill) = store(c, fills(c) + f)
    fun remove(c: Context, f: Fill) = store(c, fills(c).filterNot { it.time == f.time && it.odo == f.odo })

    class Stats(val km: Int, val litres: Double, val euros: Double) {
        val lPer100 get() = litres / km * 100
        val eurPerKm get() = euros / km
    }

    /** Full-to-full: fuel put in after one full tank, up to and including the next full tank, covers the km between them. */
    fun stats(c: Context): Stats? {
        val f = fills(c)
        var km = 0; var litres = 0.0; var euros = 0.0
        var lastFull: Fill? = null
        var l = 0.0; var e = 0.0
        for (x in f) {
            if (lastFull != null) { l += x.litres; e += x.euros }
            if (x.full) {
                if (lastFull != null && x.odo > lastFull.odo) { km += x.odo - lastFull.odo; litres += l; euros += e }
                lastFull = x; l = 0.0; e = 0.0
            }
        }
        return if (km > 0) Stats(km, litres, euros) else null
    }

    fun lPer100(c: Context) = stats(c)?.lPer100 ?: DEFAULT_L_PER_100
    fun eurPerLitre(c: Context) = fills(c).lastOrNull()?.let { if (it.litres > 0) it.euros / it.litres else null } ?: DEFAULT_EUR_PER_L

    var Context.tyrePerKm: Double
        get() = p(this).getFloat("tyre", 0.02f).toDouble()
        set(v) = p(this).edit().putFloat("tyre", v.toFloat()).apply()
    /** Pump price per litre. Malta's price is set nationally, so litres can be worked out from the euros paid. */
    var Context.pumpPrice: Double
        get() = p(this).getFloat("pump", DEFAULT_EUR_PER_L.toFloat()).toDouble()
        set(v) = p(this).edit().putFloat("pump", v.toFloat()).apply()
    var Context.servicePerKm: Double
        get() = p(this).getFloat("service", 0.03f).toDouble()
        set(v) = p(this).edit().putFloat("service", v.toFloat()).apply()

    fun fuelPerKm(c: Context) = lPer100(c) / 100 * eurPerLitre(c)
    fun costPerKm(c: Context) = fuelPerKm(c) + c.tyrePerKm + c.servicePerKm
}
