package mt.marvin.dashcam

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import mt.marvin.dashcam.Car.pumpPrice
import mt.marvin.dashcam.Car.servicePerKm
import mt.marvin.dashcam.Car.tyrePerKm
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Fill-ups (full to full), measured fuel use and running costs per km. */
class FuelActivity : Activity() {
    private lateinit var col: LinearLayout
    private fun dp(v: Number) = Ui.dp(this, v)

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(24), dp(20), dp(32)) }
        setContentView(ScrollView(this).apply { addView(col) })
        render()
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = Ui.round(this@FuelActivity, R.color.card, 22)
        setPadding(dp(18), dp(16), dp(18), dp(16))
    }

    private fun field(hint: String, value: String = "", decimal: Boolean = true) = EditText(this).apply {
        this.hint = hint
        setText(value)
        textSize = 16f
        setTextColor(getColor(R.color.fg))
        setHintTextColor(getColor(R.color.muted))
        background = Ui.round(this@FuelActivity, R.color.bg, 16)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        inputType = InputType.TYPE_CLASS_NUMBER or (if (decimal) InputType.TYPE_NUMBER_FLAG_DECIMAL else 0)
    }

    private fun num(e: EditText) = e.text.toString().replace(',', '.').toDoubleOrNull()

    private fun render() {
        val c = this
        col.removeAllViews()
        col.addView(Ui.text(c, "Fuel and costs", 26f, bold = true))
        col.addView(Ui.text(c, listOf(Car.NAME, Car.plate(c)).filter { it.isNotEmpty() }.joinToString(" · "), 14f, R.color.muted).apply { setPadding(0, dp(4), 0, 0) })

        // Summary
        col.addView(Ui.label(c, "FUEL USE"))
        val s = Car.stats(c)
        val sum = card()
        if (s != null) {
            sum.addView(Ui.text(c, "%.1f L/100 km".format(s.lPer100), 24f, bold = true))
            sum.addView(Ui.text(c, "€%.3f per km on fuel · measured over %,d km".format(s.eurPerKm, s.km), 14f, R.color.muted).apply { setPadding(0, dp(4), 0, 0) })
        } else {
            val n = Car.fills(c).count { it.full }
            sum.addView(Ui.text(c, if (n == 0) "Fill up to full and add it below. That's your starting point." else "One more full fill-up and your real fuel use shows here.", 15f))
            sum.addView(Ui.text(c, "Until then, costs use %.1f L/100 km (typical Mazda 2) and €%.2f/L.".format(Car.DEFAULT_L_PER_100, Car.DEFAULT_EUR_PER_L), 13f, R.color.muted).apply { setPadding(0, dp(6), 0, 0) })
        }
        col.addView(sum)

        // Add a fill-up
        col.addView(Ui.label(c, "ADD A FILL-UP"))
        val add = card()
        val odo = field("Odometer (km)", decimal = false)
        val euros = field("Total paid (€)")
        val price = field("Price per litre (€)", "%.3f".format(Locale.US, c.pumpPrice))
        val litres = field("Litres (optional, worked out if empty)")
        val hint = Ui.text(c, "", 13f, R.color.muted).apply { setPadding(dp(4), 0, 0, dp(8)) }
        fun update() {
            val e = num(euros); val pr = num(price)
            hint.text = if (e != null && pr != null && pr > 0 && litres.text.isEmpty()) "≈ %.2f litres".format(e / pr) else ""
        }
        val w = object : android.text.TextWatcher {
            override fun afterTextChanged(x: android.text.Editable?) = update()
            override fun beforeTextChanged(x: CharSequence?, a: Int, b: Int, d: Int) {}
            override fun onTextChanged(x: CharSequence?, a: Int, b: Int, d: Int) {}
        }
        euros.addTextChangedListener(w); price.addTextChangedListener(w); litres.addTextChangedListener(w)
        listOf(odo, euros).forEach { add.addView(it, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) }) }
        add.addView(Ui.text(c, "Price per litre (€)", 13f, R.color.muted).apply { setPadding(dp(4), dp(2), 0, dp(4)) })
        add.addView(price, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) })
        add.addView(litres, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(4) })
        add.addView(hint)
        val full = CheckBox(c).apply { text = "Filled to full"; isChecked = true; setTextColor(getColor(R.color.fg)) }
        add.addView(full)
        add.addView(Ui.button(c, "Save fill-up", primary = true) {
            val o = num(odo)?.toInt(); val e = num(euros); val pr = num(price)
            val l = num(litres) ?: if (e != null && pr != null && pr > 0) e / pr else null
            if (o == null || l == null || e == null || l <= 0) { Ui.toast(c, "Fill in the odometer and the amount paid"); return@button }
            if (pr != null && pr > 0) c.pumpPrice = pr
            val last = Car.fills(c).lastOrNull()
            if (last != null && o <= last.odo) { Ui.toast(c, "Odometer must be higher than last time (${last.odo} km)"); return@button }
            Car.add(c, Car.Fill(System.currentTimeMillis(), o, l, e, full.isChecked))
            Backup.schedule(applicationContext)
            render()
        }, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
        col.addView(add)

        // Running costs
        col.addView(Ui.label(c, "RUNNING COSTS PER KM (FOR TRIP COSTS)"))
        val rc = card()
        val tyre = field("Tyres €/km", "%.3f".format(Locale.US, c.tyrePerKm))
        val svc = field("Servicing €/km", "%.3f".format(Locale.US, c.servicePerKm))
        rc.addView(Ui.text(c, "Tyres (€ per km)", 13f, R.color.muted)); rc.addView(tyre)
        rc.addView(Ui.text(c, "Servicing and wear (€ per km)", 13f, R.color.muted).apply { setPadding(0, dp(10), 0, 0) }); rc.addView(svc)
        rc.addView(Ui.text(c, "", 14f).apply {
            text = "Total: €%.3f per km (fuel €%.3f)".format(Car.costPerKm(c), Car.fuelPerKm(c)); setPadding(0, dp(10), 0, 0)
        })
        rc.addView(Ui.button(c, "Save costs") {
            num(tyre)?.let { c.tyrePerKm = it }; num(svc)?.let { c.servicePerKm = it }
            render(); Ui.toast(c, "Saved")
        }, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        col.addView(rc)

        // History
        val fills = Car.fills(c)
        if (fills.isNotEmpty()) {
            col.addView(Ui.label(c, "FILL-UPS (LONG-PRESS TO DELETE)"))
            val h = card().apply { setPadding(dp(18), dp(6), dp(18), dp(6)) }
            val fmt = SimpleDateFormat("d MMM yyyy", Locale.getDefault())
            for (f in fills.reversed()) {
                val row = Ui.row(c).apply { setPadding(0, dp(10), 0, dp(10)) }
                row.addView(Ui.text(c, fmt.format(Date(f.time)) + "\n%,d km".format(f.odo), 14f), Ui.lp(0, WRAP_CONTENT, 1f))
                row.addView(Ui.text(c, "%.2f L · €%.2f%s".format(f.litres, f.euros, if (f.full) "" else "\npartial"), 14f, R.color.muted).apply { gravity = android.view.Gravity.END })
                row.setOnLongClickListener {
                    AlertDialog.Builder(c).setTitle("Delete this fill-up?")
                        .setPositiveButton("Delete") { _, _ -> Car.remove(c, f); render() }
                        .setNegativeButton("Cancel", null).show()
                    true
                }
                h.addView(row)
            }
            col.addView(h)
        }
    }
}
