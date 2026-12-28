package mt.marvin.dashcam

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.concurrent.thread

class MainActivity : Activity(), Cam.Listener, SaveService.Listener {

    companion object {
        /** The clips currently on the camera, shared with the player screen. */
        @Volatile var captures: List<Capture> = emptyList()
        fun find(key: String?) = captures.firstOrNull { it.key == key }
    }

    private enum class Filter { LOCKED, PARKING, ALL }
    private var filter = Filter.LOCKED
    private val selected = LinkedHashSet<String>()
    private var connecting = false
    private var loadedFrom: android.net.Network? = null // the connection the screen was last filled from

    private lateinit var dot: View
    private lateinit var statusText: TextView
    private lateinit var statusRight: TextView
    private lateinit var tripLine: TextView
    private lateinit var mainBtn: TextView
    private lateinit var parkTile: Pair<View, Pair<TextView, TextView>>
    private lateinit var fuelTile: Pair<View, Pair<TextView, TextView>>
    private lateinit var batteryRow: TextView
    private lateinit var tripTile: Pair<View, Pair<TextView, TextView>>
    private lateinit var chips: List<TextView>
    private lateinit var list: ListView
    private lateinit var empty: TextView
    private lateinit var progressCard: LinearLayout
    private lateinit var progressText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var selectBar: LinearLayout
    private lateinit var selectBtn: TextView
    private val adapter = Adapter()

    private fun dp(v: Number) = Ui.dp(this, v)

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        Updater.app = applicationContext
        val c = this
        val root = FrameLayout(c)

        // Everything above the clips scrolls away with the list, so the clips get the whole screen.
        val top = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(24), 0, 0)
        }
        val title = Ui.row(c).apply { gravity = Gravity.CENTER_VERTICAL }
        val name = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        // The plate is typed in once; touch and hold to change it.
        name.addView(Ui.text(c, "", 12f, R.color.muted, bold = true).apply {
            letterSpacing = 0.12f
            fun show() { text = Car.plate(c).ifEmpty { "Add number plate" } }
            show()
            setOnClickListener { if (Car.plate(c).isEmpty()) Car.askPlate(this@MainActivity) { show() } }
            setOnLongClickListener { Car.askPlate(this@MainActivity) { show() }; true }
        })
        name.addView(Ui.text(c, Car.NAME, 30f, bold = true).apply { setPadding(0, dp(2), 0, dp(2)) })
        title.addView(name, Ui.lp(0, WRAP_CONTENT, 1f))
        title.addView(iconButton(R.drawable.ic_settings, "Settings") { startActivity(Intent(c, SettingsActivity::class.java)) },
            Ui.lp(dp(48), dp(48)))
        top.addView(title)

        // Status card: connection status and one big button.
        val hero = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.round(c, R.color.card, 28)
            setPadding(dp(18), dp(18), dp(18), dp(18))
        }
        val status = Ui.row(c).apply { gravity = Gravity.CENTER_VERTICAL }
        dot = View(c).apply { background = Ui.round(c, R.color.muted, 5) }
        status.addView(dot, Ui.lp(dp(10), dp(10), end = dp(10)))
        statusText = Ui.text(c, "", 15f, bold = true)
        status.addView(statusText, Ui.lp(0, WRAP_CONTENT, 1f, dp(8)))
        statusRight = Ui.text(c, "", 13f, R.color.muted)
        status.addView(statusRight)
        hero.addView(status)
        tripLine = Ui.text(c, "", 12f, R.color.muted).apply { setPadding(dp(20), dp(4), 0, 0); visibility = View.GONE }
        hero.addView(tripLine)
        mainBtn = Ui.button(c, "Connect", primary = true) {
            when {
                Cam.connected -> startActivity(Intent(c, LiveActivity::class.java))
                !connecting -> connect()
            }
        }
        hero.addView(mainBtn, Ui.lp(MATCH_PARENT, dp(52)).apply { topMargin = dp(14) })
        top.addView(hero, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(14) })

        // Three quick tiles.
        val tiles = Ui.row(c)
        parkTile = tile(R.drawable.ic_pin) { if (Park.get(c) != null) Park.directions(c) else Ui.toast(c, "Connect once after a drive and I'll know where you parked") }
        fuelTile = tile(R.drawable.ic_fuel) { startActivity(Intent(c, FuelActivity::class.java)) }
        tripTile = tile(R.drawable.ic_map) { startActivity(Intent(c, TripsActivity::class.java)) }
        tiles.addView(parkTile.first, Ui.lp(0, WRAP_CONTENT, 1f, dp(10)))
        tiles.addView(fuelTile.first, Ui.lp(0, WRAP_CONTENT, 1f, dp(10)))
        tiles.addView(tripTile.first, Ui.lp(0, WRAP_CONTENT, 1f))
        top.addView(tiles, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        batteryRow = Ui.text(c, "", 14f, bold = true).apply {
            background = Ui.round(c, R.color.card, 22)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            isClickable = true
            setOnClickListener { startActivity(Intent(c, BatteryActivity::class.java)) }
        }
        top.addView(batteryRow, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })

        // Clips heading with the filter segments.
        val clipsHead = Ui.row(c).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(22), 0, dp(6)) }
        clipsHead.addView(Ui.text(c, "Clips", 20f, bold = true), Ui.lp(0, WRAP_CONTENT, 1f))
        val seg = Ui.row(c).apply { background = Ui.round(c, R.color.card, 20); setPadding(dp(3), dp(3), dp(3), dp(3)) }
        chips = Filter.values().map { f ->
            Ui.chip(c, "") { filter = f; selected.clear(); render() }.apply {
                textSize = 13f
                setPadding(dp(12), dp(7), dp(12), dp(7))
            }.also { seg.addView(it) }
        }
        clipsHead.addView(seg)
        top.addView(clipsHead)
        empty = Ui.text(c, "", 15f, R.color.muted).apply {
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(40), dp(24), dp(40))
        }
        top.addView(empty)

        list = ListView(c).apply {
            divider = null
            dividerHeight = 0
            selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            setPadding(dp(20), 0, dp(20), dp(96))
            clipToPadding = false
            addHeaderView(top, null, false)
            adapter = this@MainActivity.adapter
        }
        root.addView(list, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val frame = root

        progressCard = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.round(c, R.color.card, 22)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            elevation = dp(6).toFloat()
            visibility = View.GONE
        }
        progressText = Ui.text(c, "", 14f)
        progressCard.addView(progressText)
        progressBar = ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        progressCard.addView(progressBar, Ui.lp(MATCH_PARENT, dp(14)).apply { topMargin = dp(6) })
        frame.addView(progressCard, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply {
            setMargins(dp(12), 0, dp(12), dp(14))
        })

        selectBar = Ui.row(c).apply { visibility = View.GONE }
        selectBtn = Ui.button(c, "", primary = true) { saveSelected() }.apply { elevation = dp(6).toFloat() }
        selectBar.addView(selectBtn, Ui.lp(0, WRAP_CONTENT, 1f, dp(10)))
        selectBar.addView(Ui.button(c, "Cancel") { selected.clear(); render() }.apply { elevation = dp(6).toFloat() })
        frame.addView(selectBar, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply {
            setMargins(dp(12), 0, dp(12), dp(14))
        })
        setContentView(root)
        thread { try { Samples.send(applicationContext) } catch (e: Exception) { Log.add("Samples: $e") } }
        if (saved == null) offerRestore()

        val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        if (checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(perm), 1)
        else connect(quiet = true)
        render()
    }

    /** Once, on a phone where the app has nothing yet. */
    private fun offerRestore() {
        val p = getSharedPreferences("backup", MODE_PRIVATE)
        if (p.getBoolean("offered", false)) return
        p.edit().putBoolean("offered", true).apply()
        if (Backup.hasData(this)) return
        android.app.AlertDialog.Builder(this).setTitle("Moving from another phone?")
            .setMessage("Pick your backup in Google Drive › Mazda 2 app › Backups to bring over your trips, fuel log and settings.")
            .setPositiveButton("Choose backup") { _, _ -> startActivity(Intent(this, SettingsActivity::class.java).putExtra("restore", true)) }
            .setNegativeButton("Start fresh", null).show()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) = connect(quiet = true)

    override fun onIdle() {
        connecting = false
        runOnUiThread { setStatus(R.color.muted, "Not connected", "Connect"); render() }
    }

    override fun onResume() {
        super.onResume()
        Trips.onChange = { runOnUiThread {
            tripLine.text = Trips.progress
            tripLine.visibility = if (Trips.progress.isEmpty()) View.GONE else View.VISIBLE
            if (Trips.progress.isEmpty()) showTiles()
        } }
        Trips.onChange?.invoke()
        Cam.onChange = { runOnUiThread { cameraChanged() } }
        cameraChanged()
        SaveService.listener = this
        SaveService.current?.let { onProgress(it) }
        Thumbs.paused = false
        KeepClips.soon(applicationContext)
        if (Cam.connected && captures.isNotEmpty()) render()
        else if (!Cam.connected && !connecting && ::statusText.isInitialized && mainBtn.text == "Connect") connect(quiet = true)
    }

    override fun onPause() {
        super.onPause()
        if (SaveService.listener === this) SaveService.listener = null
        Cam.onChange = null
    }

    override fun onDestroy() {
        super.onDestroy()
        // Auto-sync keeps logging the drive after the app is closed.
        if (isFinishing && !SaveService.running && !CarSyncService.running && !PcClipsService.running) Cam.release(applicationContext)
    }

    // ---------------------------------------------------------------- connection

    /** quiet: on opening the app, only notice if the phone is already on the camera's Wi-Fi. */
    private fun connect(quiet: Boolean = false) {
        if (connecting) return
        connecting = true
        setStatus(R.color.muted, if (quiet) "Checking…" else "Looking for the dashcam…", "")
        thread {
            try { Cam.connect(applicationContext, this, quiet) }
            catch (e: Exception) { Log.add("Connect crashed: $e"); onFailed("Couldn't start connecting: ${e.message}. Tap to retry.") }
        }
    }

    override fun onNeedWifiPanel() = runOnUiThread {
        try { startActivity(Intent(android.provider.Settings.Panel.ACTION_WIFI)) } catch (_: Exception) {}
    }

    override fun onStatus(text: String) = runOnUiThread { setStatus(R.color.muted, text, "") }

    override fun onConnected() = runOnUiThread {
        // Can be told twice, by the connection itself and by whoever asked for it.
        if (!connecting && loadedFrom == Cam.network) return@runOnUiThread
        connecting = false
        loadedFrom = Cam.network
        setStatus(R.color.accent, "Connected to ${Cam.model.ifEmpty { "the dashcam" }}", "Loading…")
        refresh()
    }

    /** Keeps the open screen in step with the camera, also when auto-sync did the connecting. */
    private fun cameraChanged() {
        showTiles()
        if (Cam.connected) { if (loadedFrom != Cam.network) onConnected() }
        else if (loadedFrom != null) {
            loadedFrom = null
            if (!connecting) { setStatus(R.color.muted, "Not connected", "Connect"); render() }
        }
    }

    override fun onFailed(text: String) {
        connecting = false
        runOnUiThread {
            showPark()
            setStatus(R.color.lock, text, "Retry")
            render()
        }
    }

    private fun setStatus(color: Int, text: String, right: String) {
        dot.background = Ui.round(this, color, 5)
        statusText.text = text
        val action = right == "Retry" || right == "Connect"
        statusRight.text = if (action) "" else right
        mainBtn.text = when {
            Cam.connected -> "Live view"
            action -> right
            else -> "Connecting…"
        }
        mainBtn.alpha = if (!Cam.connected && !action) 0.6f else 1f
    }

    private fun showPark() = showTiles()

    private fun showBattery() {
        val b = Battery.all(this).lastOrNull()
        batteryRow.text = if (b == null) "Car battery · no readings yet" else "Car battery %.1f V · %s".format(b.volts, Battery.meaning(b.volts))
        batteryRow.setTextColor(getColor(if (b != null && b.volts < 12f) R.color.lock else R.color.fg))
    }

    /** Fills the Parked / Fuel / This week tiles. Cheap: reads small local files only. */
    private fun showTiles() {
        showBattery()
        val spot = Park.get(this)
        if (spot != null) {
            val t = java.time.Instant.ofEpochSecond(spot.epoch).atZone(java.time.ZoneId.systemDefault())
            val day = dayName(t.toLocalDate())
            parkTile.second.first.text = "Parked " + (if (day == "Today") "" else if (day == "Yesterday") "yest. " else t.format(DateTimeFormatter.ofPattern("d MMM "))) + t.format(DateTimeFormatter.ofPattern("HH:mm"))
            parkTile.second.second.text = "Walk there"
        } else { parkTile.second.first.text = "Parked"; parkTile.second.second.text = "Not yet" }
        val st = Car.stats(this)
        fuelTile.second.first.text = "Fuel"
        fuelTile.second.second.text = if (st != null) "%.1f L/100".format(st.lPer100) else "Add fill-up"
        val week = try { Trips.trips(this).filter { it.start >= System.currentTimeMillis() / 1000 - 7 * 86400 } } catch (_: Exception) { emptyList() }
        val km = week.sumOf { it.km }
        val big = Trips.sizeBytes(this) >= Trips.WARN_BYTES
        tripTile.second.first.text = if (big) "Trip log over 1 GB" else "This week"
        tripTile.second.first.setTextColor(getColor(if (big) R.color.lock else R.color.muted))
        tripTile.second.second.text = if (week.isEmpty()) "No trips" else "%.0f km · €%.0f".format(km, km * Car.costPerKm(this))
    }

    private fun tile(icon: Int, onClick: () -> Unit): Pair<View, Pair<TextView, TextView>> {
        val c = this
        val box = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.round(c, R.color.card, 22)
            setPadding(dp(12), dp(14), dp(12), dp(14))
            isClickable = true
            setOnClickListener { onClick() }
        }
        box.addView(ImageView(c).apply {
            setImageResource(icon)
            imageTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.chip_on_fg))
            background = Ui.round(c, R.color.chip_on, 12)
            setPadding(dp(7), dp(7), dp(7), dp(7))
        }, Ui.lp(dp(34), dp(34)))
        val small = Ui.text(c, "", 12f, R.color.muted).apply { setPadding(0, dp(10), 0, dp(2)); maxLines = 1 }
        val big = Ui.text(c, "", 14f, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        box.addView(small); box.addView(big)
        return box to (small to big)
    }

    private fun iconButton(icon: Int, desc: String, onClick: () -> Unit) = ImageView(this).apply {
        setImageResource(icon)
        contentDescription = desc
        imageTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.fg))
        background = Ui.round(this@MainActivity, R.color.card, 24)
        setPadding(dp(12), dp(12), dp(12), dp(12))
        setOnClickListener { onClick() }
    }

    private fun refresh() = thread {
        Park.fromCamera(applicationContext)
        Battery.read(applicationContext)
        try { Keep.check(applicationContext) } catch (e: Exception) { Log.add("Couldn't check the camera's settings: $e") }
        val clips = try { Cam.list() } catch (_: Exception) { null }
        val free = Cam.freeBytes()
        runOnUiThread {
            if (clips == null) { setStatus(R.color.lock, "Couldn't read the clips. Tap to retry.", "Retry"); return@runOnUiThread }
            showPark()
            captures = Capture.group(clips)
            Trips.sync(applicationContext, clips)
            if (filter == Filter.LOCKED && captures.none { it.important }) filter = Filter.ALL
            statusRight.text = if (free != null) "${gb(free)} free" else ""
            render()
        }
    }

    // ---------------------------------------------------------------- list

    private sealed class Row {
        class Day(val text: String) : Row()
        class Item(val cap: Capture) : Row()
    }

    private var rows: List<Row> = emptyList()

    private fun render() {
        val counts = mapOf(
            Filter.LOCKED to captures.count { it.important },
            Filter.PARKING to captures.count { it.parking },
            Filter.ALL to captures.size,
        )
        chips.forEachIndexed { i, chip ->
            val f = Filter.values()[i]
            chip.text = when (f) { Filter.LOCKED -> "Locked"; Filter.PARKING -> "Parking"; Filter.ALL -> "All" } +
                if (captures.isNotEmpty()) " · ${counts[f]}" else ""
            Ui.setOn(chip, f == filter)
        }
        val shown = captures.filter {
            when (filter) { Filter.LOCKED -> it.important; Filter.PARKING -> it.parking; Filter.ALL -> true }
        }
        val out = ArrayList<Row>()
        var day: LocalDate? = null
        for (cap in shown) {
            val d = cap.time.toLocalDate()
            if (d != day) { day = d; out += Row.Day(dayName(d)) }
            out += Row.Item(cap)
        }
        rows = out
        adapter.notifyDataSetChanged()
        empty.visibility = if (out.isEmpty()) View.VISIBLE else View.GONE
        empty.text = when {
            !Cam.connected -> "In the car with the camera on?\nTap Connect above."
            captures.isEmpty() -> "Loading clips…"
            filter == Filter.LOCKED -> if (captures.any { it.doorSlam }) "No locked clips, apart from ${captures.count { it.doorSlam }} likely door slams (under Parking)." else "No locked clips."
            filter == Filter.PARKING -> "No parking clips."
            else -> "No clips on the camera."
        }
        val n = selected.size
        selectBar.visibility = if (n > 0) View.VISIBLE else View.GONE
        selectBtn.text = "Save $n ${if (n == 1) "clip" else "clips"} to gallery"
        if (n > 0) progressCard.visibility = View.GONE
        else if (SaveService.running) progressCard.visibility = View.VISIBLE
    }

    private fun dayName(d: LocalDate): String {
        val today = LocalDate.now()
        return when (d) {
            today -> "Today"
            today.minusDays(1) -> "Yesterday"
            else -> d.format(DateTimeFormatter.ofPattern(if (d.year == today.year) "EEEE d MMMM" else "d MMMM yyyy"))
        }
    }

    private fun gb(b: Long) = if (b >= 1L shl 30) "%.0f GB".format(b / (1L shl 30).toDouble()) else "${b shr 20} MB"

    private fun saveSelected() {
        val caps = captures.filter { it.key in selected }
        selected.clear()
        save(caps)
    }

    private fun save(caps: List<Capture>) {
        if (!Cam.connected) { Ui.toast(this, "Not connected to the dashcam"); return }
        SaveService.save(this, caps.flatMap { it.files.values })
        progressText.text = "Starting…"
        progressCard.visibility = View.VISIBLE
        render()
    }

    private fun savedState(cap: Capture): Int = when {
        cap.files.values.all { Saved.has(this, it.name) } -> 2
        cap.files.values.any { SaveService.queued(it.name) } -> 1
        else -> 0
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(p: Int) = rows[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(p: Int) = if (rows[p] is Row.Day) 0 else 1
        override fun isEnabled(p: Int) = false

        override fun getView(p: Int, convert: View?, parent: ViewGroup): View {
            val c = this@MainActivity
            return when (val r = rows[p]) {
                is Row.Day -> ((convert as? TextView) ?: Ui.label(c, "")).apply { text = r.text }
                is Row.Item -> {
                    val h = (convert?.tag as? Holder) ?: Holder(c)
                    h.bind(r.cap)
                    h.root
                }
            }
        }
    }

    private inner class Holder(c: Context) {
        val root = FrameLayout(c)
        val card = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(8))
        }
        val front = ImageView(c)
        val rear = ImageView(c)
        val time = Ui.text(c, "", 15f, bold = true)
        val tags = Ui.row(c)
        val info = Ui.text(c, "", 13f, R.color.muted)
        val action = Ui.text(c, "", 13f, bold = true).apply { gravity = Gravity.CENTER }
        var cap: Capture? = null

        init {
            val pair = Ui.row(c)
            pair.addView(tile(c, front, "FRONT"), Ui.lp(0, WRAP_CONTENT, 1f, dp(6)))
            pair.addView(tile(c, rear, "REAR"), Ui.lp(0, WRAP_CONTENT, 1f))
            card.addView(pair)
            val meta = Ui.row(c).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), dp(9), 0, dp(2)) }
            meta.addView(time, Ui.lp(WRAP_CONTENT, WRAP_CONTENT, end = dp(8)))
            meta.addView(tags)
            meta.addView(info, Ui.lp(0, WRAP_CONTENT, 1f))
            meta.addView(action)
            card.addView(meta)
            root.addView(card, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) })
            root.tag = this
            card.setOnClickListener {
                val k = cap?.key ?: return@setOnClickListener
                if (selected.isNotEmpty()) toggle(k)
                else startActivity(Intent(c, PlayerActivity::class.java).putExtra("key", k))
            }
            card.setOnLongClickListener { cap?.key?.let { toggle(it) }; true }
            action.setOnClickListener { cap?.let { if (savedState(it) == 0) save(listOf(it)) } }
        }

        private fun toggle(k: String) {
            if (!selected.remove(k)) selected += k
            render()
        }

        fun bind(cap: Capture) {
            this.cap = cap
            val c = this@MainActivity
            val sel = cap.key in selected
            card.background = Ui.round(c, R.color.card, 22).apply { if (sel) setStroke(dp(3), getColor(R.color.accent)) }
            Thumbs.show(c, cap.front, front)
            Thumbs.show(c, cap.rear, rear)
            rear.visibility = if (cap.rear == null) View.INVISIBLE else View.VISIBLE
            time.text = cap.time.format(DateTimeFormatter.ofPattern("HH:mm"))
            tags.removeAllViews()
            if (cap.doorSlam) tags.addView(tag(c, "Door?", R.color.card, R.color.muted).apply { background = Ui.round(c, R.color.bg, 8) })
            else if (cap.locked) tags.addView(tag(c, "Locked", R.color.lock, R.color.on_lock))
            if (cap.parking) tags.addView(tag(c, "Parking", R.color.chip_on, R.color.chip_on_fg))
            info.text = "${cap.size shr 20} MB"
            when (savedState(cap)) {
                2 -> { action.text = if (cap.files.values.any { SaveService.keeps(c, it) }) "✓ Kept" else if (Drive.on(c)) "✓ Saved" else "✓ In gallery"; action.setTextColor(getColor(R.color.muted)); action.background = null; action.setPadding(0, 0, 0, 0) }
                1 -> { action.text = "Saving…"; action.setTextColor(getColor(R.color.muted)); action.background = null; action.setPadding(0, 0, 0, 0) }
                else -> {
                    action.text = if (cap.files.values.any { SaveService.keeps(c, it) }) "Keep" else "Save"
                    action.setTextColor(getColor(R.color.on_accent))
                    action.background = Ui.round(c, R.color.accent, 16)
                    action.setPadding(dp(14), dp(7), dp(14), dp(7))
                }
            }
        }

        private fun tag(c: Context, s: String, bg: Int, fg: Int) = Ui.text(c, s, 11f, fg, bold = true).apply {
            background = Ui.round(c, bg, 8)
            setPadding(dp(8), dp(3), dp(8), dp(3))
            layoutParams = Ui.lp(WRAP_CONTENT, WRAP_CONTENT, end = dp(6))
        }

        private fun tile(c: Context, img: ImageView, label: String): View {
            val f = object : FrameLayout(c) {
                override fun onMeasure(w: Int, h: Int) {
                    val width = MeasureSpec.getSize(w)
                    super.onMeasure(w, MeasureSpec.makeMeasureSpec(width * 9 / 16, MeasureSpec.EXACTLY))
                }
            }
            f.background = Ui.round(c, R.color.bg, 14)
            f.clipToOutline = true
            img.scaleType = ImageView.ScaleType.CENTER_CROP
            f.addView(img, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            f.addView(TextView(c).apply {
                text = label
                textSize = 10f
                setTextColor(Color.WHITE)
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                background = android.graphics.drawable.GradientDrawable().apply { setColor(0x77000000); cornerRadius = dp(8).toFloat() }
                setPadding(dp(6), dp(2), dp(6), dp(2))
            }, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(6), 0, 0, dp(5)) })
            return f
        }
    }

    // ---------------------------------------------------------------- saving

    override fun onProgress(p: SaveService.Progress) = runOnUiThread {
        val clip = p.clip ?: return@runOnUiThread
        val lens = when (clip.lens) { 'F' -> "front"; 'R' -> "rear"; else -> clip.lens.toString() }
        progressText.text = "Saving ${p.done + 1} of ${p.total} · ${clip.time.format(DateTimeFormatter.ofPattern("HH:mm"))} $lens · %.0f MB/s".format(p.speed / (1 shl 20))
        progressBar.progress = if (p.size > 0) (p.bytes * 1000 / p.size).toInt().coerceAtMost(1000) else 0
        if (selected.isEmpty()) progressCard.visibility = View.VISIBLE
    }

    override fun onSaved(clip: Clip) = runOnUiThread { adapter.notifyDataSetChanged() }

    override fun onFinished(failed: List<String>, deleted: Int) = runOnUiThread {
        progressCard.visibility = View.GONE
        Ui.toast(this, when {
            failed.isNotEmpty() -> "${failed.size} clip(s) didn't save. Kept ones finish on your next drive, or tap to try again."
            deleted > 0 -> "Saved to the gallery and removed from the camera"
            Drive.on(this) -> "Saved to your gallery. Your PC gets them next time you're on Wi-Fi."
            else -> "Saved to the gallery (Dashcam album)"
        })
        if (deleted > 0) refresh() else adapter.notifyDataSetChanged()
    }
}
