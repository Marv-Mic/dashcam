package mt.marvin.dashcam

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.IBinder
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Auto-sync: when the phone connects to the car's Bluetooth, quietly join the dashcam's Wi-Fi, pull new trips
 * (GPS only, never footage) and keep the car's position fresh; when the car's Bluetooth drops, the last position
 * becomes the parking spot and the dashcam's Wi-Fi is let go. Works with mobile data off: it only talks to the camera.
 */
object CarSync {
    private fun p(c: Context) = c.getSharedPreferences("carsync", Context.MODE_PRIVATE)
    fun car(c: Context): String? = p(c).getString("addr", null)
    fun carName(c: Context): String? = p(c).getString("name", null)
    fun setCar(c: Context, addr: String?, name: String?) = p(c).edit().putString("addr", addr).putString("name", name).apply()


    /**
     * Says "Turn on Wi-Fi" for the camera's voice control, at 60% volume at least. Blocks until done.
     * [phone] = out of the phone's own speaker (heard whatever the car stereo is playing), otherwise wherever
     * media plays, which is the car's speakers when it's on Bluetooth audio.
     */
    @Synchronized fun say(c: Context, phone: Boolean = true, needed: () -> Boolean = { true }) {
        val am = c.getSystemService(AudioManager::class.java)
        val file = java.io.File(c.cacheDir, "wifi.wav")
        if (!synthesize(c, file) || !needed()) return
        // Media volume is kept per output, so the phone's speaker uses the alarm volume instead.
        val stream = if (phone) AudioManager.STREAM_ALARM else AudioManager.STREAM_MUSIC
        val before = am.getStreamVolume(stream)
        val target = (am.getStreamMaxVolume(stream) * 0.6).toInt()
        val finished = CountDownLatch(1)
        val player = MediaPlayer()
        try {
            player.setAudioAttributes(AudioAttributes.Builder()
                .setUsage(if (phone) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            player.setDataSource(file.path)
            if (phone) am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }?.let { player.setPreferredDevice(it) }
            player.setOnCompletionListener { finished.countDown() }
            player.setOnErrorListener { _, _, _ -> finished.countDown(); true }
            player.prepare()
            if (before < target) am.setStreamVolume(stream, target, 0)
            player.start()
            val ended = finished.await(8, TimeUnit.SECONDS)
            Log.add("Auto-sync: said \"Turn on Wi-Fi\" from the ${if (phone) "phone" else "car/media output"}${if (ended) "" else " (didn't finish)"}")
        } catch (e: Exception) { Log.add("Auto-sync: couldn't play the phrase: $e") }
        finally {
            player.release()
            try { if (before < target) am.setStreamVolume(stream, before, 0) } catch (_: Exception) {}
        }
    }

    private fun synthesize(c: Context, file: java.io.File): Boolean {
        val ready = CountDownLatch(1)
        val status = AtomicInteger(TextToSpeech.ERROR)
        val t = TextToSpeech(c.applicationContext) { status.set(it); ready.countDown() }
        try {
            if (!ready.await(15, TimeUnit.SECONDS) || status.get() != TextToSpeech.SUCCESS) {
                Log.add("Auto-sync: the phone's voice didn't start"); return false
            }
            t.language = java.util.Locale.UK
            val made = CountDownLatch(1)
            val ok = AtomicBoolean(false)
            t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) { ok.set(true); made.countDown() }
                @Deprecated("old API") override fun onError(id: String?) { made.countDown() }
            })
            t.synthesizeToFile("Turn on Wi-Fi", null, file, "wifi")
            made.await(15, TimeUnit.SECONDS)
            if (!ok.get()) Log.add("Auto-sync: the phone's voice couldn't make the phrase")
            return ok.get()
        } finally { t.shutdown() }
    }
}

class CarBluetooth : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        @Suppress("DEPRECATION")
        val dev: BluetoothDevice = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE) ?: return
        if (dev.address != CarSync.car(c)) return
        val on = i.action == BluetoothDevice.ACTION_ACL_CONNECTED
        try { Trips.addBluetooth(c, on) } catch (e: Exception) { Log.add("Trips: $e") }
        Log.add("Car Bluetooth ${if (on) "connected" else "disconnected"}")
        try {
            if (on) c.startForegroundService(Intent(c, CarSyncService::class.java).setAction("on"))
            else if (CarSyncService.running) c.startService(Intent(c, CarSyncService::class.java).setAction("off"))
        } catch (e: Exception) { Log.add("Auto-sync couldn't start: $e") }
    }
}

class CarSyncService : Service(), Cam.Listener {
    /** Android 15 and later allow 6 hours a day of this in the background; past that the service has to stop itself. */
    override fun onTimeout(startId: Int, type: Int) { stopSelf() }

    companion object {
        @Volatile var running = false
        private const val MAX_REJOINS = 5
    }
    @Volatile private var driving = false
    @Volatile private var joinedOnce = false // this drive
    @Volatile private var drive = 0 // counts Bluetooth connects, so a brief drop can't leave two sets of retries
    private var awake: PowerManager.WakeLock? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("carsync", "Syncing with the car", NotificationManager.IMPORTANCE_MIN))
        startForeground(4, Notification.Builder(this, "carsync").setSmallIcon(R.drawable.ic_launcher_fg)
            .setContentTitle("${Car.NAME}: syncing trips with the dashcam").setOngoing(true).build(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (i?.action == "off") { finish(); return START_NOT_STICKY }
        if (!running) {
            running = true; driving = true; joinedOnce = false
            val me = ++drive
            // With the screen off the phone would doze through the waits below, and nothing would be said.
            if (awake == null) awake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mazda2:carsync").apply { setReferenceCounted(false) }
            awake?.acquire(4 * 3600_000L)
            Log.add("Auto-sync: started, giving the camera time to boot")
            TripClips.driveStarted(applicationContext)
            Thread {
                try {
                    // The camera switches its Wi-Fi off in parking mode and has no "Wi-Fi on at start" setting,
                    // but it obeys voice commands: say "Turn on Wi-Fi" through the car speakers (Bluetooth audio).
                    // Wait for the camera to boot (and other gadgets' start-up chimes) before speaking,
                    // then repeat the phrase every 20 s, up to 5 times, until the phone joins the Wi-Fi.
                    // Tries alternate between the phone's speaker and the car's, as the stereo may be on the radio.
                    Thread.sleep(12_000)
                    if (!running || me != drive) return@Thread
                    CarSync.say(applicationContext, phone = true)
                    Thread {
                        for (n in 2..5) {
                            Thread.sleep(20_000)
                            if (!waiting(me)) break
                            Log.add("Auto-sync: asking the camera again ($n/5)")
                            CarSync.say(applicationContext, phone = n % 2 == 1) { waiting(me) }
                        }
                    }.start()
                    Cam.connect(applicationContext, this, quiet = false)
                } catch (e: Exception) { Log.add("Auto-sync connect: $e") }
                follow(me)
            }.start()
        }
        return START_NOT_STICKY
    }


    override fun onDestroy() { awake?.let { if (it.isHeld) it.release() }; super.onDestroy() }

    override fun onStatus(text: String) {}
    override fun onNeedWifiPanel() { Log.add("Auto-sync: camera Wi-Fi not known yet, connect once from the app"); finish() }
    override fun onIdle() {}
    override fun onFailed(text: String) = Log.add("Auto-sync: $text")
    override fun onConnected() { joinedOnce = true; Log.add("Auto-sync: connected to the dashcam") }

    /** Still in this drive and not on the camera's Wi-Fi yet. */
    private fun waiting(me: Int) = running && me == drive && !Cam.joined && !Cam.connected

    /** Once per drive: voice control on for next time, then the trips the app hasn't read yet. */
    private fun catchUp(): Boolean {
        try { Keep.check(applicationContext) } catch (e: Exception) { Log.add("Auto-sync: couldn't check the camera's settings: $e") }
        val clips = try { Cam.list() } catch (_: Exception) { emptyList() }
        if (clips.isEmpty()) return false
        MainActivity.captures = Capture.group(clips)
        Trips.sync(applicationContext, clips)
        return true
    }

    /** Joins the camera again. Asks it to turn its Wi-Fi on when a plain rejoin didn't help. */
    private fun rejoin(me: Int, attempt: Int) {
        // Android stops looking after a while. If the camera was never found, look again straight away.
        Thread.sleep(if (joinedOnce) 10_000 else 1_000)
        if (!driving || me != drive || Cam.connected || Cam.joining) return
        Log.add("Auto-sync: joining the camera again ($attempt/$MAX_REJOINS)")
        if (attempt > 1) CarSync.say(applicationContext) { waiting(me) }
        try { Cam.connect(applicationContext, this, quiet = false) } catch (e: Exception) { Log.add("Auto-sync connect: $e") }
    }

    /**
     * Logs the route as you drive, one small position request every 5 s. The clips can't give us this drive:
     * the last ones are still being recorded when you park, and then the camera's Wi-Fi is gone.
     * Runs until the car's Bluetooth drops, joining the camera again whenever the connection is lost.
     */
    private fun follow(me: Int) {
        var last: Gps.Point? = null   // last reading
        var kept: Gps.Point? = null   // last one written down
        var parkedAt = 0L
        var voltsAt = 0L
        var count = 0
        var misses = 0
        var missedInARow = 0
        var rejoins = 0
        var caughtUpTries = 0
        var caughtUp = false
        try {
            while (driving && me == drive) {
                if (!Cam.connected) {
                    if (Cam.joining) { Thread.sleep(1_000); continue }
                    if (rejoins >= MAX_REJOINS) { Log.add("Auto-sync: gave up on the camera for this drive"); break }
                    rejoin(me, ++rejoins)
                    continue
                }
                if (KeepClips.wanted(applicationContext).isNotEmpty()) TripClips.tick(applicationContext)
                if (!caughtUp && caughtUpTries < 3) { caughtUpTries++; caughtUp = catchUp() }
                if (caughtUp) TripClips.tick(applicationContext)
                val p = try { Park.here() } catch (_: Exception) { null }
                if (p == null) {
                    misses++
                    if (++missedInARow >= 2 && !Cam.stillThere(applicationContext)) { missedInARow = 0; continue }
                } else {
                    missedInARow = 0; rejoins = 0
                    val before = last
                    val secs = if (before == null) 0L else p.epoch - before.epoch
                    val kmh = if (before == null || secs <= 0) 0f else (Gps.dist(before, p) / secs * 3.6).toFloat()
                    if (kmh < 250) {
                        TripClips.kmh = kmh
                        val now = Gps.Point(p.epoch, p.lat, p.lon, kmh)
                        val k = kept
                        if (k == null || Gps.dist(k, now) > 15 || now.epoch - k.epoch >= 60) {
                            Trips.addLive(applicationContext, now); kept = now; count++
                        }
                        if (now.epoch - parkedAt >= 60) { Park.update(applicationContext, now); parkedAt = now.epoch }
                    }
                    last = p
                }
                val t = System.currentTimeMillis()
                if (t - voltsAt >= 60_000) { Battery.read(applicationContext); voltsAt = t; Cam.onChange?.invoke() }
                Thread.sleep(5_000)
            }
        } finally {
            last?.let {
                Park.update(applicationContext, it)
                val at = java.time.Instant.ofEpochSecond(Park.get(applicationContext)?.epoch ?: 0).atZone(java.time.ZoneId.systemDefault()).toLocalTime().withNano(0)
                Log.add("Auto-sync: parking spot saved, from $at")
            } ?: Log.add("Auto-sync: no position this drive, parking spot not changed")
            Log.add("Auto-sync: logged $count positions live ($misses readings without one)")
            Trips.onChange?.invoke()
            Backup.schedule(applicationContext)
            if (me == drive && running) finish()
        }
    }

    @Synchronized private fun finish() {
        if (!running) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return }
        driving = false
        running = false
        TripClips.driveEnded(applicationContext)
        Thread {
            // Let a trip sync in progress finish its current clip, then let go of the camera (unless you're saving clips).
            // The camera's Wi-Fi often stays on after parking: fetch the drive's last clips for as long as it answers,
            // ten minutes at most, then let go so it doesn't draw on the car battery.
            var waited = 0
            while (!running && (Trips.syncing && waited < 20 || Cam.connected && !TripClips.finished && waited < 1200)) {
                TripClips.tick(applicationContext)
                if (waited % 240 == 120 && Cam.connected) Battery.read(applicationContext) // resting voltage, for the trip list
                Thread.sleep(500); waited++
            }
            if (!running && Cam.connected) Battery.read(applicationContext)
            Log.add("Auto-sync: stayed ${waited / 2} s after parking, " + if (!Cam.connected) "camera out of reach" else if (TripClips.finished) "all of this drive copied" else "time was up")
            if (running) return@Thread // the car reconnected meanwhile: leave the new sync alone
            TripClips.stop = true
            waited = 0
            while (!running && TripClips.running && waited < 20) { Thread.sleep(500); waited++ }
            if (running) return@Thread
            PcClips.stop = true
            if (!SaveService.running) Cam.release(applicationContext)
            Log.add("Auto-sync: done")
            if (TripClips.copied(applicationContext).isNotEmpty()) {
                getSystemService(NotificationManager::class.java).notify(4, Notification.Builder(this, "carsync").setSmallIcon(R.drawable.ic_launcher_fg)
                    .setContentTitle("${Car.NAME}: getting your trip ready for the PC").setOngoing(true).build())
                try { TripClips.shrinkNow(applicationContext) { running } } catch (e: Exception) { Log.add("Trip footage: $e") }
            }
            PcClips.schedule(applicationContext) // whatever is left, on Wi-Fi
            if (running) return@Thread
            awake?.let { if (it.isHeld) it.release() }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }.start()
    }
}
