package mt.marvin.dashcam

import mt.marvin.dashcam.Drive.driveUrl

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.concurrent.thread

/** Gear screen: the camera's own settings, what happens after saving, the test report and app updates. */
class SettingsActivity : Activity() {
    private lateinit var camBox: LinearLayout
    private lateinit var testOut: TextView
    private lateinit var shareBtn: TextView
    private lateinit var updateBtn: TextView
    private val SAVE_BACKUP = 21
    private val OPEN_BACKUP = 22
    private val PICK_FOLDER = 23
    private var lastTest = ""
    private var values: MutableMap<Int, Int> = mutableMapOf()

    private fun dp(v: Number) = Ui.dp(this, v)

    private lateinit var folderText: android.widget.TextView
    private lateinit var folderReset: View
    private fun showFolder() { folderText.text = Folder.label(this); folderReset.visibility = if (Folder.picked(this) == null) View.GONE else View.VISIBLE }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        val c = this
        val col = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(32))
        }
        col.addView(Ui.text(c, "Settings", 26f, bold = true))

        // After saving
        col.addView(Ui.label(c, "AFTER SAVING A CLIP"))
        val p = Cam.prefs(c)
        val keep = Ui.chip(c, "Keep on camera") {}
        val del = Ui.chip(c, "Delete from camera") {}
        fun showDel() { val d = p.getBoolean("delete_after", false); Ui.setOn(keep, !d); Ui.setOn(del, d) }
        keep.setOnClickListener { p.edit().putBoolean("delete_after", false).apply(); showDel() }
        del.setOnClickListener { p.edit().putBoolean("delete_after", true).apply(); showDel() }
        showDel()
        val r = Ui.row(c)
        r.addView(keep, Ui.lp(0, WRAP_CONTENT, 1f, dp(8)))
        r.addView(del, Ui.lp(0, WRAP_CONTENT, 1f))
        col.addView(r)

        // Where saved clips go
        col.addView(Ui.label(c, "WHERE CLIPS ARE SAVED"))
        val sf = card()
        folderText = Ui.text(c, "", 15f, bold = true)
        sf.addView(folderText)
        sf.addView(Ui.text(c, if (Folder.found()) "Tap Choose folder. It opens on your Dashcam folder: tap Use this folder, then Allow. Clips you saved before stay where they are." else "To use a folder next to Movies and Music, tap Choose folder, make a new folder there called Dashcam, then tap Use this folder. Clips you saved before stay where they are.", 14f, R.color.muted).apply { setPadding(0, dp(6), 0, 0) })
        val sfr = Ui.row(c)
        sfr.addView(Ui.button(c, "Choose folder", primary = true) {
            try { @Suppress("DEPRECATION") startActivityForResult(Folder.ask(), PICK_FOLDER) } catch (_: Exception) { Ui.toast(c, "This phone has no folder picker") }
        }, Ui.lp(0, WRAP_CONTENT, 1f, dp(10)))
        folderReset = Ui.button(c, "Use Movies") { Folder.reset(c); showFolder() }
        sfr.addView(folderReset, Ui.lp(0, WRAP_CONTENT, 1f))
        sf.addView(sfr, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        col.addView(sf)
        showFolder()

        // Camera settings
        camBox = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        col.addView(camBox)

        // Test
        col.addView(Ui.label(c, "TEST THE CAMERA"))
        val t = card()
        t.addView(Ui.text(c, "Checks each thing the app asks the camera for. If something doesn't work, share the report with me.", 14f, R.color.muted))
        val tr = Ui.row(c)
        tr.addView(Ui.button(c, "Run test", primary = true) { runTest() }.apply { setOnLongClickListener { runTest(true); true } }, Ui.lp(0, WRAP_CONTENT, 1f, dp(10)))
        shareBtn = Ui.button(c, "Share report") { Log.share(c, lastTest.ifEmpty { "(test not run)" }) }
        tr.addView(shareBtn, Ui.lp(0, WRAP_CONTENT, 1f))
        t.addView(tr, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        testOut = Ui.text(c, "", 12f).apply { setTextIsSelectable(true); visibility = View.GONE; setPadding(0, dp(12), 0, 0); typeface = android.graphics.Typeface.MONOSPACE }
        t.addView(testOut)
        col.addView(t)

        // Clips for the computer
        col.addView(Ui.label(c, "REVIEW CLIPS ON YOUR PC"))
        val pc = card()
        pc.addView(Ui.text(c, "Copies your ${PcClips.BATCH} newest locked parking moments from the camera, front and rear. Once you're on Wi-Fi they're shrunk and sent to Drive › Mazda 2 app › Dashcam clips, ready to label on your PC. Tap again another time for the next ${PcClips.BATCH}. Nothing is deleted from the camera.", 14f, R.color.muted))
        val pcState = Ui.text(c, "", 13f).apply { setPadding(0, dp(8), 0, 0) }
        pc.addView(pcState)
        val pcBtn = Ui.button(c, "", primary = true) {
            when {
                PcClipsService.running -> PcClips.stop = true
                !Drive.on(c) -> Ui.toast(c, "Connect Google Drive first, further down this page")
                !Cam.connected -> Ui.toast(c, "Connect to the dashcam first")
                else -> startForegroundService(android.content.Intent(c, PcClipsService::class.java))
            }
        }
        pc.addView(pcBtn, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        col.addView(pc)
        val tick = object : Runnable {
            override fun run() {
                if (isDestroyed) return
                val copied = PcClips.copied(c).size; val waiting = Drive.waiting(c)
                pcState.text = when {
                    PcClipsService.running -> PcClips.progress
                    copied > 0 -> "$copied copied, waiting for Wi-Fi to shrink and upload"
                    waiting > 0 -> "$waiting waiting to upload"
                    else -> ""
                }
                pcState.visibility = if (pcState.text.isEmpty()) View.GONE else View.VISIBLE
                pcBtn.text = if (PcClipsService.running) "Stop copying" else "Copy parking clips"
                pcBtn.postDelayed(this, 1500)
            }
        }
        tick.run()

        // Trip footage
        col.addView(Ui.label(c, "TRIP FOOTAGE ON YOUR PC"))
        val tf = card()
        tf.addView(Ui.text(c, "Copies a trip's front and rear clips while you drive, shrinks them once you park, and uploads them on Wi-Fi. On your PC, pick the trip and press Watch. Copying goes on after parking while the camera is in reach; the rest is picked up on your next drives, along with earlier drives still on the card. Keep there also saves the original to your gallery: at once if the phone still has it, otherwise first thing on your next drive. Trips leave Drive after 14 days, or sooner if footage passes the limit set on the PC page (7.5 GB), unless you keep them. If the camera ever misses a clip, copying switches itself off.", 14f, R.color.muted))
        val tr2 = Ui.row(c)
        val chips = listOf("Off" to TripClips.OFF, "Next trip" to TripClips.NEXT, "Every trip" to TripClips.EVERY).map { (name, m) ->
            Ui.chip(c, name) {}.also { it.tag = m; tr2.addView(it, Ui.lp(0, WRAP_CONTENT, 1f, if (m == TripClips.EVERY) 0 else dp(8))) }
        }
        chips.forEach { chip -> chip.setOnClickListener { TripClips.setMode(c, chip.tag as Int) } }
        tf.addView(tr2, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        val tfState = Ui.text(c, "", 13f).apply { setPadding(0, dp(8), 0, 0) }
        tf.addView(tfState)
        col.addView(tf)
        var shownMode = -1
        val tfTick = object : Runnable {
            override fun run() {
                if (isDestroyed) return
                val m = TripClips.mode(c)
                if (m != shownMode) { shownMode = m; chips.forEach { Ui.setOn(it, it.tag == m) } }
                val left = TripClips.missing(c); val here = TripClips.copied(c).size
                tfState.text = listOfNotNull(
                    TripClips.problem(c).ifEmpty { null },
                    if (m != TripClips.OFF && !Drive.on(c)) "Connect Google Drive first, further down this page." else null,
                    if (m != TripClips.OFF && CarSync.car(c) == null) "Needs auto-sync with your car's Bluetooth." else null,
                    if (TripClips.running) "Copying from the camera now." else null,
                    if (left > 0) "$left clips still to copy on your next drives." else null,
                    if (here > 0) "$here copied, shrinking once you're parked." else null,
                ).joinToString("\n")
                tfState.visibility = if (tfState.text.isEmpty()) View.GONE else View.VISIBLE
                tfState.postDelayed(this, 1500)
            }
        }
        tfTick.run()

        // Parking sounds
        col.addView(Ui.label(c, "TEACH IT REAL BUMPS"))
        val sc = card()
        sc.addView(Ui.text(c, "Collects the sound, position and sensor records of your 20 newest locked parking clips, without the video, so real bumps can be told from false alarms. Stay near the car until it's done. The file then uploads to your Google Drive by itself on Wi-Fi.", 14f, R.color.muted))
        sc.addView(Ui.button(c, "Collect parking sounds", primary = true) { b -> collectSounds(b as android.widget.TextView) }, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        col.addView(sc)

        // Wi-Fi
        col.addView(Ui.label(c, "DASHCAM WI-FI"))
        val w = card()
        val ssid = p.getString("ssid", null)
        w.addView(Ui.text(c, if (ssid != null) "Remembered: $ssid" else "Not set up yet. The first time, pick the camera from Android's Wi-Fi list.", 14f, R.color.muted))
        val pass = android.widget.EditText(c).apply {
            setText(p.getString("pass", Cam.DEFAULT_PASS))
            hint = "Wi-Fi password"
            textSize = 15f
            setTextColor(getColor(R.color.fg))
            background = Ui.round(c, R.color.bg, 16)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(e: android.text.Editable?) { p.edit().putString("pass", e.toString()).apply() }
                override fun beforeTextChanged(a: CharSequence?, b: Int, cc: Int, d: Int) {}
                override fun onTextChanged(a: CharSequence?, b: Int, cc: Int, d: Int) {}
            })
        }
        w.addView(Ui.text(c, "Password (the camera shows it on its screen when its Wi-Fi is on)", 13f, R.color.muted).apply { setPadding(0, dp(12), 0, dp(6)) })
        w.addView(pass)
        w.addView(Ui.button(c, "Change the camera's password") { changeWifiPassword(pass) }, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        w.addView(Ui.button(c, "Forget and pick again") {
            Cam.forget(applicationContext); Ui.toast(c, "Forgotten. Open the app in the car to pick the camera again.")
        }, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        col.addView(w)

        // Auto-sync with the car
        col.addView(Ui.label(c, "AUTO-SYNC WITH THE CAR"))
        val asc = card()
        val carName = CarSync.carName(c)
        asc.addView(Ui.text(c, if (carName != null) "On, using \"$carName\"" else "Off", 15f, bold = true))
        asc.addView(Ui.text(c, "When your phone connects to the car's Bluetooth, the phone says \"Turn on Wi-Fi\" through the car speakers (the camera's voice control), quietly joins the dashcam, picks up new trips and where the car is, and lets go when you switch off. No footage, no mobile data needed. Set it up once while connected to the camera, so voice control gets switched on.", 13f, R.color.muted).apply { setPadding(0, dp(6), 0, 0) })
        asc.addView(Ui.button(c, if (carName != null) "Change car" else "Pick your car's Bluetooth", primary = carName == null) { pickCar() },
            Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        asc.addView(Ui.button(c, "Play \"Turn on Wi-Fi\" now") { thread { CarSync.say(applicationContext) } },
            Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
        if (carName != null) asc.addView(Ui.button(c, "Turn off") { CarSync.setCar(c, null, null); recreate() },
            Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
        col.addView(asc)

        // Google Drive
        intent?.data?.getQueryParameter("u")?.let { u ->
            // Any web page can open this link, so nothing changes until you say yes.
            intent.data = null
            if (u.startsWith("https://script.google.com/") && u != c.driveUrl) android.app.AlertDialog.Builder(this)
                .setTitle(if (Drive.on(c)) "Change where your clips go?" else "Connect Google Drive?")
                .setMessage("Your clips and backups, including where you've driven, will be sent to this address. Only connect if you just opened your own \"Mazda 2 → Google Drive\" page.\n\n" + u.take(200))
                .setPositiveButton("Connect") { _, _ -> c.driveUrl = u; Ui.toast(c, "Google Drive connected"); recreate() }
                .setNegativeButton("Cancel", null).show()
        }
        col.addView(Ui.label(c, "GOOGLE DRIVE"))
        val dv = card()
        if (Drive.on(c)) {
            val n = Drive.waiting(c)
            dv.addView(Ui.text(c, "Saved clips go to Drive › Mazda 2 app › Dashcam clips", 15f, bold = true))
            dv.addView(Ui.text(c, "They wait on the phone until you're on Wi-Fi with internet (never mobile data), upload in the background, then leave the phone. You get one notification when they're all in." +
                if (n > 0) "\n$n waiting to upload." else "", 13f, R.color.muted).apply { setPadding(0, dp(6), 0, 0) })
            dv.addView(Ui.button(c, "Turn off") { c.driveUrl = ""; recreate() }, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        } else {
            dv.addView(Ui.text(c, "Send saved clips to Google Drive on Wi-Fi, then remove them from the phone. One-time setup, about 5 minutes on a computer.", 14f))
            val link = android.widget.EditText(c).apply {
                hint = "Paste the Drive link (script.google.com/…)"
                textSize = 14f
                setTextColor(getColor(R.color.fg)); setHintTextColor(getColor(R.color.muted))
                background = Ui.round(c, R.color.bg, 16)
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }
            dv.addView(link, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
            val r = Ui.row(c)
            r.addView(Ui.button(c, "How to set up") {
                startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://github.com/Marv-Mic/dashcam/blob/main/script/SETUP.md")))
            }, Ui.lp(0, WRAP_CONTENT, 1f, dp(10)))
            r.addView(Ui.button(c, "Connect", primary = true) {
                val u = link.text.toString().trim()
                if (!u.startsWith("https://script.google.com/")) { Ui.toast(c, "That isn't a script.google.com link"); return@button }
                c.driveUrl = u; recreate()
            }, Ui.lp(0, WRAP_CONTENT, 1f))
            dv.addView(r, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        }
        col.addView(dv)
        if (Drive.on(c) && android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7)

        // Backup
        col.addView(Ui.label(c, "BACKUP AND NEW PHONE"))
        col.addView(backupCard())

        // Trips
        col.addView(Ui.label(c, "TRIPS ON THIS PHONE"))
        val tc = card()
        val mb = Trips.sizeBytes(c) / 1048576.0
        tc.addView(Ui.text(c, "%.1f MB of trip log (GPS points only, no video).".format(mb), 15f))
        tc.addView(Ui.text(c, "About 10 MB a year. All of it is kept; the home screen warns you if it ever passes 1 GB.", 13f, R.color.muted).apply { setPadding(0, dp(6), 0, 0) })
        col.addView(tc)

        // App
        col.addView(Ui.label(c, "APP"))
        val a = card()
        a.addView(Ui.text(c, "Version build ${Updater.current(c)}", 14f, R.color.muted))
        updateBtn = Ui.button(c, "Check for update") { update() }
        a.addView(updateBtn, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        a.addView(Ui.button(c, "Privacy policy") { try { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://marv-mic.github.io/bedroom-light/privacy.html"))) } catch (_: Exception) {} }, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
        col.addView(a)

        setContentView(ScrollView(c).apply { addView(col) })
        loadCamera()
        if (saved == null && intent?.getBooleanExtra("restore", false) == true) pickBackup()
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = Ui.round(this@SettingsActivity, R.color.card, 22)
        setPadding(dp(18), dp(16), dp(18), dp(16))
    }

    // ---------------------------------------------------------------- camera settings

    private fun loadCamera() {
        camBox.removeAllViews()
        camBox.addView(Ui.label(this, "CAMERA SETTINGS"))
        if (!Cam.connected) {
            camBox.addView(card().apply { addView(Ui.text(this@SettingsActivity, "Connect to the dashcam to change its settings.", 14f, R.color.muted)) })
            return
        }
        val loading = Ui.text(this, "Reading the camera's settings…", 14f, R.color.muted)
        camBox.addView(loading)
        thread {
            val s = Cam.status()
            runOnUiThread {
                values = s.toMutableMap()
                camBox.removeView(loading)
                if (s.isEmpty()) {
                    camBox.addView(card().apply { addView(Ui.text(this@SettingsActivity, "The camera didn't send its settings. Run the test below and share it with me.", 14f, R.color.muted)) })
                    return@runOnUiThread
                }
                if (!Cam.model.uppercase().startsWith("A329")) {
                    camBox.addView(Ui.text(this, "Made for the A329S. Your ${Cam.model} may name some options differently.", 13f, R.color.muted).apply { setPadding(dp(4), 0, 0, dp(8)) })
                }
                // One-tap fixes only show while the camera isn't already set that way.
                if (!Keep.clockMatches(s)) camBox.addView(card().apply {
                    addView(Ui.text(this@SettingsActivity, "Camera clock", 15f, bold = true))
                    addView(Ui.text(this@SettingsActivity, "Sets the camera's time zone and daylight saving to match your phone, then sets its clock to your phone's time.", 13f, R.color.muted).apply { setPadding(0, dp(4), 0, dp(10)) })
                    val b = Ui.button(this@SettingsActivity, "Fix the time", primary = true) {}
                    b.setOnClickListener {
                        b.text = "Fixing…"
                        thread {
                            val ok = fixTime()
                            runOnUiThread { b.text = if (ok) "Done, camera time matches your phone" else "Didn't fully apply, try again"; loadCamera() }
                        }
                    }
                    addView(b)
                }, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(6) })
                if (Keep.PARKING.any { (id, v) -> s[id] != null && s[id] != v }) camBox.addView(card().apply {
                    addView(Ui.text(this@SettingsActivity, "Best parking setup", 15f, bold = true))
                    addView(Ui.text(this@SettingsActivity, "Films quietly while you're parked, so a knock is saved with what happened before it, and only knocks are locked, not passing cars. At 12.4 V the camera sleeps and wakes only on an impact. You see every change before it's made, and you can undo it.", 13f, R.color.muted).apply { setPadding(0, dp(4), 0, dp(12)) })
                    addView(Ui.button(this@SettingsActivity, "See the changes", primary = true) { parkingSetup(Keep.PARKING, undo = false) })
                }, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(6) })
                val before = Keep.before(this)
                if (before.any { (id, v) -> s[id] != null && s[id] != v }) camBox.addView(card().apply {
                    addView(Ui.text(this@SettingsActivity, "Parking setup changed by this app", 15f, bold = true))
                    addView(Ui.text(this@SettingsActivity, "Puts the camera's parking settings back to what they were.", 13f, R.color.muted).apply { setPadding(0, dp(4), 0, dp(12)) })
                    addView(Ui.button(this@SettingsActivity, "Undo") { parkingSetup(before, undo = true) })
                }, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(6) })
                for (g in Settings.groups) {
                    val items = g.items.filter { it.cmd in s }
                    if (items.isEmpty()) continue
                    camBox.addView(Ui.text(this, g.name, 15f, bold = true).apply { setPadding(dp(4), dp(14), 0, dp(8)) })
                    val box = card().apply { setPadding(dp(18), dp(4), dp(18), dp(4)) }
                    items.forEachIndexed { i, it -> box.addView(settingRow(it, i > 0)) }
                    camBox.addView(box)
                }
            }
        }
    }

    private fun settingRow(st: Settings.Setting, divider: Boolean): View {
        val c = this
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(13), 0, dp(13))
        }
        row.addView(Ui.text(c, st.name, 15f), Ui.lp(0, WRAP_CONTENT, 1f, dp(12)))
        val v = Ui.text(c, label(st), 14f, R.color.accent, bold = true).apply { gravity = Gravity.END }
        row.addView(v, Ui.lp(WRAP_CONTENT, WRAP_CONTENT))
        row.setOnClickListener {
            val cur = st.options.indexOfFirst { it.first == values[st.cmd] }
            AlertDialog.Builder(c)
                .setTitle(st.name)
                .setSingleChoiceItems(st.options.map { it.second }.toTypedArray(), cur) { d, which ->
                    d.dismiss()
                    val want = st.options[which].first
                    v.text = "Saving…"
                    thread {
                        val ok = applySetting(st.cmd, want)
                        runOnUiThread {
                            if (ok) values[st.cmd] = want
                            v.text = label(st)
                            if (!ok) Ui.toast(c, "The camera didn't accept that change")
                        }
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        if (!divider) return row
        return LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            addView(View(c).apply { setBackgroundColor(getColor(R.color.bg)) }, Ui.lp(MATCH_PARENT, dp(1)))
            addView(row)
        }
    }

    /** Shows what would change, applies it, then reads the camera again to see what really stuck. */
    private fun parkingSetup(wanted: List<Pair<Int, Int>>, undo: Boolean) {
        val known = Settings.groups.flatMap { it.items }.associateBy { it.cmd }
        fun name(id: Int, v: Int?) = known[id]?.options?.firstOrNull { it.first == v }?.second ?: "$v"
        val now = values.toMap()
        val todo = wanted.filter { (id, v) -> now[id] != null && now[id] != v }
        AlertDialog.Builder(this).setTitle(if (undo) "Put these back?" else "Change these?")
            .setMessage(todo.joinToString("\n\n") { (id, v) -> "${known[id]?.name ?: id}\n${name(id, now[id])}  →  ${name(id, v)}" })
            .setNegativeButton("Cancel", null)
            .setPositiveButton(if (undo) "Undo" else "Apply") { _, _ ->
                Ui.toast(this, "Changing the camera…")
                if (!undo) Keep.setBefore(this, Keep.PARKING.mapNotNull { (id, _) -> now[id]?.let { id to it } })
                thread {
                    todo.forEach { (id, v) -> applySetting(id, v) }
                    val after = try { Cam.status() } catch (_: Exception) { emptyMap() }
                    val wrong = todo.filter { (id, v) -> after[id] != v }
                    if (undo && wrong.isEmpty()) Keep.setBefore(applicationContext, emptyList())
                    Log.add("Parking setup${if (undo) " undone" else ""}: ${todo.size - wrong.size} of ${todo.size} changes confirmed" + wrong.joinToString("") { " ${it.first}=${after[it.first]}" })
                    runOnUiThread {
                        if (!isDestroyed) AlertDialog.Builder(this).setTitle(if (wrong.isEmpty()) "Done" else "Not everything changed")
                            .setMessage(if (wrong.isEmpty()) "I read the camera again and all ${todo.size} changes are there." + (if (undo) "" else "\n\nPlease check that the camera's own screen says Low Bitrate & Impact.")
                                else if (after.isEmpty()) "Couldn't read the camera again. Reconnect and check." else "Still different: " + wrong.joinToString { known[it.first]?.name ?: "${it.first}" })
                            .setPositiveButton("OK", null).show()
                        loadCamera()
                    }
                }
            }.show()
    }

    private fun label(st: Settings.Setting): String {
        val cur = values[st.cmd] ?: return "?"
        return st.options.firstOrNull { it.first == cur }?.second ?: "Option $cur"
    }

    /** Some settings only change while the camera isn't recording: pause it briefly, then resume. */
    // ---------------------------------------------------------------- auto-sync car

    @android.annotation.SuppressLint("MissingPermission")
    private fun pickCar() {
        if (checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.BLUETOOTH_CONNECT), 11); return
        }
        val bt = getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter
        val devs = bt?.bondedDevices?.toList()?.sortedBy { it.name ?: "" } ?: emptyList()
        if (devs.isEmpty()) { Ui.toast(this, "No paired Bluetooth devices. Is Bluetooth on?"); return }
        android.app.AlertDialog.Builder(this).setTitle("Which one is your car?")
            .setItems(devs.map { it.name ?: it.address }.toTypedArray()) { _, i -> associate(devs[i].address, devs[i].name ?: devs[i].address) }
            .setNegativeButton("Cancel", null).show()
    }

    /** Pairs the car with the app in Android's eyes, so the app may sync in the background when it connects. */
    private fun associate(addr: String, name: String) {
        CarSync.setCar(this, addr, name)
        if (Cam.connected) thread { Log.add("Voice control on for auto-sync -> ${applySetting(9227, 1)}") }
        val cdm = getSystemService(android.companion.CompanionDeviceManager::class.java)
        if (cdm == null) { recreate(); return }
        @Suppress("DEPRECATION")
        if (cdm.associations.any { it.equals(addr, ignoreCase = true) }) { recreate(); return }
        val req = android.companion.AssociationRequest.Builder()
            .addDeviceFilter(android.companion.BluetoothDeviceFilter.Builder().setAddress(addr).build())
            .setSingleDevice(true).build()
        val done = { runOnUiThread { recreate() } }
        try {
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                cdm.associate(req, mainExecutor, object : android.companion.CompanionDeviceManager.Callback() {
                    override fun onAssociationPending(sender: android.content.IntentSender) {
                        startIntentSenderForResult(sender, 12, null, 0, 0, 0)
                    }
                    override fun onAssociationCreated(info: android.companion.AssociationInfo) { Log.add("Car linked for auto-sync"); done() }
                    override fun onFailure(error: CharSequence?) { Log.add("Car link failed: $error"); Ui.toast(this@SettingsActivity, "Android didn't allow it: $error"); done() }
                })
            } else {
                @Suppress("DEPRECATION")
                cdm.associate(req, object : android.companion.CompanionDeviceManager.Callback() {
                    @Deprecated("old API") override fun onDeviceFound(sender: android.content.IntentSender) { startIntentSenderForResult(sender, 12, null, 0, 0, 0) }
                    override fun onFailure(error: CharSequence?) { Log.add("Car link failed: $error"); done() }
                }, null)
            }
        } catch (e: Exception) { Log.add("Car link: $e"); done() }
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        if (code == 11 && res.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) pickCar()
    }

    private fun collectSounds(b: android.widget.TextView) {
        if (!Cam.connected) { Ui.toast(this, "Connect to the dashcam first"); return }
        b.isEnabled = false
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        thread {
            val r = try { Result.success(Samples.collect(applicationContext) { s -> runOnUiThread { b.text = s } }) }
                catch (e: Exception) { Log.add("Samples failed: $e"); Result.failure(e) }
            runOnUiThread {
                window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                b.isEnabled = true
                b.text = "Collect parking sounds"
                r.onFailure { Ui.toast(this, "That didn't work: ${it.message}") }
                r.onSuccess { (uri, n) ->
                    thread { try { Samples.send(applicationContext) } catch (e: Exception) { Log.add("Samples: $e") } }
                    fun share() = startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND)
                        .setType("application/zip").putExtra(android.content.Intent.EXTRA_STREAM, uri)
                        .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION), "Send parking sounds"))
                    if (!isDestroyed) android.app.AlertDialog.Builder(this).setTitle("$n clips collected")
                        .setMessage("Saved in your phone's Downloads as \"Mazda 2 parking sounds\"." + if (Drive.on(this)) "\n\nNothing else to do: it uploads to your Google Drive by itself once you're on Wi-Fi." else "")
                        .setPositiveButton("Done", null)
                        .setNeutralButton("Share it myself") { _, _ -> share() }.show()
                }
            }
        }
    }

    /** Sets a new password on the camera and saves it here, so the app keeps joining by itself. */
    private fun changeWifiPassword(field: android.widget.EditText) {
        if (!Cam.connected) { Ui.toast(this, "Connect to the dashcam first"); return }
        val letters = "abcdefghjkmnpqrstuvwxyz23456789"
        val r = java.security.SecureRandom()
        val box = android.widget.EditText(this).apply {
            setText(String(CharArray(10) { letters[r.nextInt(letters.length)] }))
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        }
        val wrap = android.widget.FrameLayout(this).apply { setPadding(dp(24), dp(8), dp(24), 0); addView(box) }
        android.app.AlertDialog.Builder(this).setTitle("New camera Wi-Fi password")
            .setMessage("Here's a random one, or type your own: 8 to 16 letters and numbers. The app remembers it, and the camera shows it on its screen whenever its Wi-Fi is on.")
            .setView(wrap)
            .setPositiveButton("Change") { _, _ ->
                val new = box.text.toString().trim()
                thread {
                    val problem = Cam.changePassword(applicationContext, new)
                    runOnUiThread {
                        if (problem == null) field.setText(new)
                        if (!isDestroyed) android.app.AlertDialog.Builder(this).setTitle(if (problem == null) "Password changed" else "Not changed")
                            .setMessage(problem ?: "The camera's Wi-Fi restarts now, so the connection drops. Go back and tap Connect. If the camera's Wi-Fi stays off, turn it on with its Wi-Fi button.")
                            .setPositiveButton("OK", null).show()
                    }
                }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun backupCard(): View {
        val c = this
        val b = card()
        val done = Backup.lastDone(c)
        val problem = Backup.lastProblem(c)
        val state = Ui.text(c, when {
            !Drive.on(c) -> "Automatic backup is off"
            done == 0L -> "No backup in Google Drive yet"
            else -> "Backed up " + java.time.Instant.ofEpochMilli(done).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM, HH:mm"))
        }, 15f, bold = true)
        b.addView(state)
        b.addView(Ui.text(c, "Trips, fuel log, battery voltage, parking spot and app settings. Not the videos.", 13f, R.color.muted).apply { setPadding(0, dp(6), 0, 0) })
        b.addView(Ui.text(c, if (Drive.on(c)) "Goes to your own Drive › Mazda 2 app › Backups after each drive, on Wi-Fi only." else "Connect Google Drive above and it backs up after each drive, on Wi-Fi only. Until then, save a file yourself.", 13f, R.color.muted).apply { setPadding(0, dp(6), 0, 0) })
        if (Drive.on(c) && problem.isNotEmpty()) b.addView(Ui.text(c,
            if (problem == "update") "The Mazda 2 Drive script needs its update before automatic backup works." else "Last try didn't work: $problem", 13f, R.color.lock).apply { setPadding(0, dp(6), 0, 0) })
        fun add(text: String, primary: Boolean = false, f: () -> Unit) =
            b.addView(Ui.button(c, text, primary) { f() }, Ui.lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
        if (Drive.on(c)) add("Back up now", primary = true) {
            if (!Backup.hasData(c)) Ui.toast(c, "Nothing to back up yet")
            else {
                val before = Backup.lastDone(c)
                Backup.schedule(applicationContext, now = true)
                state.text = "Backing up…"
                var checks = 0
                val watch = object : Runnable {
                    override fun run() {
                        if (isDestroyed) return
                        val at = Backup.lastDone(c)
                        val trouble = Backup.lastProblem(c)
                        when {
                            at != before -> state.text = "Backed up just now"
                            ++checks < 30 -> state.postDelayed(this, 1000)
                            trouble.isNotEmpty() -> state.text = "Backup didn't work: $trouble"
                            else -> state.text = "Not backed up yet. It'll go by itself once Wi-Fi is available."
                        }
                    }
                }
                state.postDelayed(watch, 1000)
            }
        }
        add("Save a backup file") {
            startActivityForResult(android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(android.content.Intent.CATEGORY_OPENABLE).setType("application/gzip")
                .putExtra(android.content.Intent.EXTRA_TITLE, Backup.FILE_NAME), SAVE_BACKUP)
        }
        add("Restore a backup") { pickBackup() }
        return b
    }

    private fun pickBackup() = startActivityForResult(android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT)
        .addCategory(android.content.Intent.CATEGORY_OPENABLE).setType("*/*"), OPEN_BACKUP)

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, result: Int, data: android.content.Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(code, result, data)
        if (code == 12) { recreate(); return }
        val uri = data?.data
        if (result != RESULT_OK || uri == null) return
        if (code == PICK_FOLDER) { Ui.toast(this, Folder.pick(this, uri) ?: "New clips go to ${Folder.label(this)}"); showFolder(); return }
        if (code == SAVE_BACKUP) thread {
            try {
                contentResolver.openOutputStream(uri, "wt")!!.use { it.write(Backup.make(applicationContext)) }
                Ui.toast(this, "Backup saved")
            } catch (e: Exception) { Log.add("Backup file: $e"); Ui.toast(this, "Couldn't save the backup: ${e.message}") }
        }
        if (code == OPEN_BACKUP) thread {
            val b = try { contentResolver.openInputStream(uri)!!.use { it.readBytes() }.let { Backup.open(it) } } catch (e: Exception) { Log.add("Backup file: $e"); null }
            runOnUiThread { if (b == null) Ui.toast(this, "That isn't a Mazda 2 backup file") else confirmRestore(b) }
        }
    }

    private fun confirmRestore(b: Backup.Contents) {
        if (isFinishing) return
        val day = java.time.Instant.ofEpochSecond(b.made).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm"))
        android.app.AlertDialog.Builder(this).setTitle("Restore this backup?")
            .setMessage("From $day, with ${b.trips} trips and ${b.fills} fill-ups. It's added to what's on this phone; nothing is removed.")
            .setPositiveButton("Restore") { _, _ -> thread {
                val ok = try { Backup.restore(applicationContext, b); true } catch (e: Exception) { Log.add("Restore failed: $e"); false }
                runOnUiThread {
                    if (ok) { Ui.toast(this, "Restored. Pick your car's Bluetooth under Auto-sync to finish."); if (!isDestroyed) recreate() }
                    else Ui.toast(this, "The restore didn't finish. Share the report with me.")
                }
            } }
            .setNegativeButton("Cancel", null).show()
    }

    /** Time zone (8212) and daylight saving (9323) like the phone, then date (3005) and time (3006) from the phone. */
    private fun fixTime(): Boolean {
        val (label, zoneIdx, dst) = Keep.phoneZone()
        var ok = true
        if (zoneIdx != null) ok = applySetting(8212, zoneIdx) && ok else Log.add("Time zone $label not in the camera's list")
        ok = applySetting(9323, dst) && ok
        Keep.keepClock(applicationContext)
        try {
            Cam.cmd(2001, par = 0)
            Thread.sleep(800)
            val t = java.time.LocalDateTime.now()
            Cam.cmd(3005, str = t.format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd")))
            Cam.cmd(3006, str = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss")))
        } catch (e: Exception) { Log.add("Setting the camera clock failed: $e"); ok = false } finally {
            try { Cam.cmd(2001, par = 1) } catch (_: Exception) {}
        }
        Log.add("Camera time: zone $label, daylight saving $dst, clock set -> ${if (ok) "ok" else "partly"}")
        return ok
    }

    /** Changes a setting and remembers it as your choice. */
    private fun applySetting(cmd: Int, value: Int): Boolean = putSetting(cmd, value).also {
        if (it) { Keep.chose(applicationContext, cmd, value); Keep.remember(applicationContext) }
    }

    private fun putSetting(cmd: Int, value: Int): Boolean {
        if (Cam.set(cmd, value)) return true
        if (cmd !in Settings.RECORD_GATED) return false
        return try {
            Cam.cmd(2001, par = 0)
            Thread.sleep(1000)
            Cam.set(cmd, value)
        } catch (_: Exception) { false } finally {
            try { Cam.cmd(2001, par = 1) } catch (_: Exception) {}
        }
    }

    // ---------------------------------------------------------------- test + update

    private fun runTest(full: Boolean = false) {
        testOut.visibility = View.VISIBLE
        testOut.text = "Testing…"
        thread {
            val out = Log.runTest(full)
            lastTest = out
            runOnUiThread { testOut.text = out }
        }
    }

    private fun update() = Updater.tap(this) { updateBtn.text = it }
}
