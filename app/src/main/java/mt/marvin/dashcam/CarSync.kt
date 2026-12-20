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
import android.os.IBinder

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


    /** Says "Turn on Wi-Fi" for the camera's voice control, at 60% media volume at least. Blocks until done. */
    fun say(c: Context) {
        val done = java.util.concurrent.CountDownLatch(1)
        val t = android.speech.tts.TextToSpeech(c.applicationContext) { done.countDown() }
        done.await(5, java.util.concurrent.TimeUnit.SECONDS)
        t.language = java.util.Locale.UK
        t.setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA)
            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
        // Phone media volume to 60% just for this, then back to what it was.
        val am = c.getSystemService(android.media.AudioManager::class.java)
        val stream = android.media.AudioManager.STREAM_MUSIC
        val before = am.getStreamVolume(stream)
        val target = (am.getStreamMaxVolume(stream) * 0.6).toInt()
        val finished = java.util.concurrent.CountDownLatch(1)
        t.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { finished.countDown() }
            @Deprecated("old API") override fun onError(id: String?) { finished.countDown() }
        })
        try { if (before < target) am.setStreamVolume(stream, target, 0) } catch (_: Exception) {}
        t.speak("Turn on Wi-Fi", android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "wifi")
        finished.await(8, java.util.concurrent.TimeUnit.SECONDS)
        Thread.sleep(500)
        try { if (before < target) am.setStreamVolume(stream, before, 0) } catch (_: Exception) {}
        Thread { Thread.sleep(1000); t.shutdown() }.start()
        Log.add("Auto-sync: said \"Turn on Wi-Fi\" to the camera")
    }
}

class CarBluetooth : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        @Suppress("DEPRECATION")
        val dev: BluetoothDevice = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE) ?: return
        if (dev.address != CarSync.car(c)) return
        val on = i.action == BluetoothDevice.ACTION_ACL_CONNECTED
        Log.add("Car Bluetooth ${if (on) "connected" else "disconnected"}")
        try {
            if (on) c.startForegroundService(Intent(c, CarSyncService::class.java).setAction("on"))
            else if (CarSyncService.running) c.startService(Intent(c, CarSyncService::class.java).setAction("off"))
        } catch (e: Exception) { Log.add("Auto-sync couldn't start: $e") }
    }
}

class CarSyncService : Service(), Cam.Listener {
    companion object { @Volatile var running = false }
    @Volatile private var driving = false

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("carsync", "Syncing with the car", NotificationManager.IMPORTANCE_MIN))
        startForeground(4, Notification.Builder(this, "carsync").setSmallIcon(R.drawable.ic_launcher_fg)
            .setContentTitle("${Car.NAME}: syncing trips with the dashcam").setOngoing(true).build(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (i?.action == "off") { finish(); return START_NOT_STICKY }
        if (!running) {
            running = true; driving = true
            Thread {
                try {
                    // The camera switches its Wi-Fi off in parking mode and has no "Wi-Fi on at start" setting,
                    // but it obeys voice commands: say "Turn on Wi-Fi" through the car speakers (Bluetooth audio).
                    // Wait for the camera to boot (and other gadgets' start-up chimes) before speaking,
                    // then repeat the phrase every 20 s, up to 4 times, until the Wi-Fi joins.
                    Thread.sleep(18_000)
                    if (!running) return@Thread
                    CarSync.say(applicationContext)
                    Thread {
                        for (n in 2..4) {
                            Thread.sleep(20_000)
                            if (!running || Cam.connected) break
                            Log.add("Auto-sync: asking the camera again ($n/4)"); CarSync.say(applicationContext)
                        }
                    }.start()
                    Cam.connect(applicationContext, this, quiet = false)
                } catch (e: Exception) { Log.add("Auto-sync connect: $e"); finish() }
            }.start()
        }
        return START_NOT_STICKY
    }


    override fun onStatus(text: String) {}
    override fun onNeedWifiPanel() { Log.add("Auto-sync: camera Wi-Fi not known yet, connect once from the app"); finish() }
    override fun onIdle() = finish()
    override fun onFailed(text: String) { Log.add("Auto-sync: $text"); finish() }

    override fun onConnected() {
        Log.add("Auto-sync: connected to the dashcam")
        Thread {
            try {
                // Voice control must be on for next time.
                if (Cam.status()[9227] == 0) Log.add("Auto-sync: voice control on -> ${Cam.set(9227, 1)}")
                Park.fromCamera(applicationContext)
                val clips = try { Cam.list() } catch (_: Exception) { null }
                if (clips != null) { MainActivity.captures = Capture.group(clips); Trips.sync(applicationContext, clips) }
                // Keep the car's position fresh while driving (one small request a minute), so the last one is where you parked.
                while (driving && Cam.connected) {
                    Thread.sleep(60_000)
                    if (driving) Park.fromCamera(applicationContext)
                }
            } catch (e: Exception) { Log.add("Auto-sync stopped: $e") }
            finish()
        }.start()
    }

    @Synchronized private fun finish() {
        if (!running) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return }
        driving = false
        running = false
        Thread {
            // Let a trip sync in progress finish its current clip, then let go of the camera (unless you're saving clips).
            var waited = 0
            while (Trips.syncing && waited < 20) { Thread.sleep(500); waited++ }
            if (!SaveService.running) Cam.release(applicationContext)
            Log.add("Auto-sync: done")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }.start()
    }
}
