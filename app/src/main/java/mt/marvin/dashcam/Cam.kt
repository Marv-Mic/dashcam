package mt.marvin.dashcam

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Everything that talks to the dashcam. The camera runs its own Wi-Fi with a small web server
 * (Novatek "netapp" interface, same as the official app uses). The phone joins that Wi-Fi only for
 * this app, so the rest of the phone keeps using mobile data.
 */
object Cam {
    const val DEFAULT_HOST = "192.168.1.254"
    const val DEFAULT_PASS = "12345678"

    @Volatile var network: Network? = null
    @Volatile var host: String = DEFAULT_HOST
    @Volatile var model: String = ""
    @Volatile private var callback: ConnectivityManager.NetworkCallback? = null
    private var watcher: ConnectivityManager.NetworkCallback? = null

    /** The camera serves one request at a time and drops overlapping ones, so every request queues here. */
    val lock = ReentrantLock(true)

    fun prefs(c: Context) = c.getSharedPreferences("cam", Context.MODE_PRIVATE)

    val connected get() = network != null

    /** Told when the camera connects or goes away, whoever asked for it, and when auto-sync has new readings. */
    @Volatile var onChange: (() -> Unit)? = null

    /** A Wi-Fi request is running and the camera hasn't answered yet. */
    val joining get() = callback != null && network == null

    /** The phone has joined the camera's Wi-Fi, even if the camera isn't answering yet. */
    @Volatile var joined = false
        private set

    /** Lets go of a connection Android has already dropped. True if there still is one. */
    fun stillThere(c: Context): Boolean {
        val n = network ?: return false
        if (c.getSystemService(ConnectivityManager::class.java).getNetworkCapabilities(n) != null) return true
        Log.add("The camera's Wi-Fi is gone")
        if (n == network) release(c)
        return false
    }

    interface Listener {
        fun onStatus(text: String)
        fun onConnected()
        fun onFailed(text: String)
        fun onNeedWifiPanel() {}
        fun onIdle() {}
    }

    /** Find the camera: first a Wi-Fi the phone is already on, otherwise ask Android to join it. */
    /** quiet = only check whether the phone is already on the camera's Wi-Fi; never pop up anything. */
    fun connect(c: Context, l: Listener, quiet: Boolean = false) {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        network?.let { n -> if (probe(n, host) != null) { l.onConnected(); return } }
        // Just looking, while auto-sync is already joining: leave its request alone.
        if (quiet && joining) { l.onIdle(); return }
        release(c)

        // Already joined from the Wi-Fi settings?
        @Suppress("DEPRECATION")
        for (n in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(n) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
            var h = gateway(cm.getLinkProperties(n))
            var fw = probe(n, h)
            if (fw == null && h != DEFAULT_HOST) { h = DEFAULT_HOST; fw = probe(n, h) }
            if (fw != null) { use(c, n, h, fw); l.onConnected(); return }
        }

        if (quiet) { l.onIdle(); return }

        val p = prefs(c)
        val ssid = p.getString("ssid", null)
        // Usually the saved password. Every third miss it tries an older or the factory one, in case the camera
        // went back to it (this model can lose its settings when it's without power for days).
        val passes = listOf(p.getString("pass", DEFAULT_PASS)!!, p.getString("pass_old", "")!!, DEFAULT_PASS).filter { it.length >= 8 }.distinct()
        val other = passes.size > 1 && misses % 3 == 2
        val pass = if (other) passes[1 + (misses / 3) % (passes.size - 1)] else passes[0]
        if (other) Log.add("Trying the camera's earlier or factory Wi-Fi password")
        // Known camera: ask Android for exactly that Wi-Fi (it joins without asking after the first time).
        // First time we don't know its name yet: you join it once from the Wi-Fi panel and the app
        // learns the name from the camera. (Android refuses a request that matches every network.)

        val lock = Object()
        var done = false

        // Try a Wi-Fi network; the first one that turns out to be the camera wins.
        fun tryNetwork(n: Network, fromRequest: Boolean, attempts: Int) {
            Thread {
                for (i in 0 until attempts) { // the camera's web server can take a few seconds after Wi-Fi joins
                    synchronized(lock) { if (done) return@Thread }
                    var h = gateway(cm.getLinkProperties(n))
                    var fw = probe(n, h)
                    if (fw == null && h != DEFAULT_HOST) { h = DEFAULT_HOST; fw = probe(n, h) }
                    val found = fw
                    if (found != null) {
                        synchronized(lock) { if (done) return@Thread; done = true }
                        watcher?.let { try { cm.unregisterNetworkCallback(it) } catch (_: Exception) {} }
                        watcher = null
                        // Keep the Wi-Fi request open even when the watcher got here first: it may be the request's
                        // own network, and Android drops that the moment the request is taken back.
                        use(c, n, h, found)
                        rememberSsid(c)
                        l.onConnected()
                        return@Thread
                    }
                    Thread.sleep(700)
                }
                if (fromRequest) {
                    synchronized(lock) { if (done) return@Thread; done = true }
                    release(c)
                    l.onFailed("Joined the Wi-Fi but the camera isn't answering. Tap to try again.")
                }
            }.start()
        }

        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) {
                Log.add("Wi-Fi request: joined")
                joined = true
                l.onStatus("Talking to the camera…")
                tryNetwork(n, true, 15)
            }
            override fun onUnavailable() {
                Log.add("Wi-Fi request: unavailable")
                misses++
                callback = null
                synchronized(lock) { if (done) return }
                l.onFailed(if (ssid == null) "Couldn't find the dashcam's Wi-Fi. Is the camera's Wi-Fi on? Tap to try again."
                           else "Couldn't join $ssid. Is the camera's Wi-Fi on? Tap to try again.")
            }
            override fun onLost(n: Network) {
                joined = false
                if (n == network) { release(c); l.onFailed("Lost the dashcam's Wi-Fi. Tap to reconnect.") }
            }
        }
        if (ssid != null) {
            Log.add("Requesting Wi-Fi $ssid")
            l.onStatus("Joining $ssid…")
            try {
                val spec = WifiNetworkSpecifier.Builder().setSsid(ssid).apply { if (pass.isNotEmpty()) setWpa2Passphrase(pass) }.build()
                val req = NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .setNetworkSpecifier(spec)
                    .build()
                callback = cb
                cm.requestNetwork(req, cb, 120000)
            } catch (e: Exception) {
                Log.add("Wi-Fi request refused: ${e.message}")
                callback = null
            }
        } else {
            Log.add("First time: waiting for you to join the camera's Wi-Fi")
            l.onStatus("Join your dashcam's Wi-Fi (the password is on the camera's screen). The app picks it up straight away.")
            l.onNeedWifiPanel()
        }

        // Also notice if you join the camera from the Wi-Fi settings while we wait.
        val w = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) { tryNetwork(n, false, 3) }
        }
        watcher = w
        try {
            cm.registerNetworkCallback(NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build(), w)
        } catch (_: Exception) {}

        // Gentle hint if it's taking a while.
        Thread {
            Thread.sleep(25000)
            synchronized(lock) { if (done) return@Thread }
            l.onStatus("Still looking… Is the camera's Wi-Fi on? (Wi-Fi button on the camera, or wait ~30 s after starting the car)")
        }.start()
    }

    @Volatile private var misses = 0

    /** Gives the camera's Wi-Fi a new password, checks the camera has it, then restarts its Wi-Fi. Null when it worked. */
    fun changePassword(c: Context, new: String): String? {
        if (!Regex("[A-Za-z0-9]{8,16}").matches(new)) return "Use 8 to 16 letters and numbers, no spaces."
        val p = prefs(c)
        val old = p.getString("pass", DEFAULT_PASS)
        return try {
            get("/?custom=1&cmd=3004&str=$new", 8000, quiet = true) // quiet: the password stays out of the log
            Thread.sleep(500)
            val now = tag(get("/?custom=1&cmd=3029", 8000, quiet = true), "PASSPHRASE")
            if (now != new) { Log.add("Camera Wi-Fi password: the camera didn't take the new one"); return "The camera didn't take it. Nothing has changed." }
            p.edit().putString("pass_old", old).putString("pass", new).commit()
            Log.add("Camera Wi-Fi password changed")
            try { get("/?custom=1&cmd=3018", 4000, quiet = true) } catch (_: Exception) {} // the Wi-Fi drops here
            null
        } catch (e: Exception) { Log.add("Camera Wi-Fi password: ${e.javaClass.simpleName}"); "Lost the camera while changing it. Check the password on the camera's screen." }
    }

    private fun use(c: Context, n: Network, h: String, fw: String) {
        misses = 0
        Log.add("Connected: host $h, firmware $fw")
        network = n
        host = h
        model = Regex("VIOFO_([A-Z0-9]+)", RegexOption.IGNORE_CASE).find(fw)?.groupValues?.get(1)?.uppercase()
            ?: fw.substringBefore("_V").ifEmpty { "Viofo" }
        onChange?.invoke()
    }

    /** Ask the camera for its own Wi-Fi name so next time Android can join it without asking. */
    private fun rememberSsid(c: Context) {
        try {
            val r = cmd(3029)
            val ssid = tag(r, "SSID")
            val pass = tag(r, "PASSPHRASE") ?: tag(r, "PASSWORD")
            Log.add("Camera Wi-Fi name: ${ssid ?: "unknown"}")
            if (ssid.isNullOrBlank()) return
            val e = prefs(c).edit().putString("ssid", ssid)
            if (!pass.isNullOrBlank() && pass != prefs(c).getString("pass", DEFAULT_PASS)) {
                e.putString("pass_old", prefs(c).getString("pass", DEFAULT_PASS)).putString("pass", pass)
                Log.add("The camera's Wi-Fi password is different from the saved one; saved the camera's")
            }
            e.apply()
        } catch (_: Exception) {}
    }

    /** The video player can't be told which network to use, so the app is tied to the camera only while it plays. */
    fun bindForPlayback(c: Context, on: Boolean) {
        c.getSystemService(ConnectivityManager::class.java).bindProcessToNetwork(if (on) network else null)
    }

    fun forget(c: Context) { prefs(c).edit().remove("ssid").apply(); release(c) }

    fun release(c: Context) {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        callback?.let { try { cm.unregisterNetworkCallback(it) } catch (_: Exception) {} }
        watcher?.let { try { cm.unregisterNetworkCallback(it) } catch (_: Exception) {} }
        callback = null
        watcher = null
        val had = network != null
        network = null
        joined = false
        cm.bindProcessToNetwork(null)
        if (had) onChange?.invoke()
    }

    private fun gateway(lp: LinkProperties?): String {
        lp ?: return DEFAULT_HOST
        lp.dhcpServerAddress?.hostAddress?.let { return it }
        lp.routes.firstOrNull { it.isDefaultRoute && it.gateway != null }?.gateway?.hostAddress?.let { return it }
        return DEFAULT_HOST
    }

    /** Returns the firmware string if a Viofo camera answers on this network, else null. */
    private fun probe(n: Network, h: String): String? = try {
        val con = n.openConnection(URL("http://$h/?custom=1&cmd=3012")) as HttpURLConnection
        con.connectTimeout = 2000; con.readTimeout = 3000
        try {
            val body = con.inputStream.bufferedReader().use { it.readText() }
            tag(body, "String")?.takeIf { it.isNotBlank() } ?: if (body.contains("<Function>")) "Viofo" else null
        } finally { con.disconnect() }
    } catch (_: Exception) { null }

    // ---------------------------------------------------------------- requests

    fun open(pathAndQuery: String, timeoutMs: Int = 10000): HttpURLConnection {
        val n = network ?: throw IllegalStateException("Not connected to the dashcam")
        val con = n.openConnection(URL("http://$host$pathAndQuery")) as HttpURLConnection
        con.connectTimeout = 5000
        con.readTimeout = timeoutMs
        return con
    }

    fun get(pathAndQuery: String, timeoutMs: Int = 10000, quiet: Boolean = false): String = lock.withLock {
        try {
            val con = open(pathAndQuery, timeoutMs)
            try {
                val body = con.inputStream.bufferedReader().use { it.readText() }
                if (!quiet) Log.add("GET $pathAndQuery -> ${con.responseCode}, ${body.length} chars: ${body.take(160).replace(Regex("\\s+"), " ")}")
                body
            } finally { con.disconnect() }
        } catch (e: Exception) {
            if (!quiet) Log.add("GET $pathAndQuery failed: ${e.javaClass.simpleName} ${e.message}")
            throw e
        }
    }

    fun cmd(cmd: Int, par: Int? = null, str: String? = null): String {
        val q = StringBuilder("/?custom=1&cmd=$cmd")
        if (par != null) q.append("&par=$par")
        if (str != null) q.append("&str=").append(URLEncoder.encode(str, "UTF-8").replace("%2F", "/"))
        return get(q.toString())
    }

    fun tag(body: String, name: String): String? =
        Regex("<$name>([^<]*)</$name>", RegexOption.IGNORE_CASE).find(body)?.groupValues?.get(1)?.trim()

    fun url(path: String) = "http://$host$path"

    // ---------------------------------------------------------------- files

    fun list(): List<Clip> {
        val out = ArrayList<Clip>()
        try {
            val xml = get("/?custom=1&cmd=3015&par=1", 30000)
            for (m in Regex("<File>(.*?)</File>", RegexOption.DOT_MATCHES_ALL).findAll(xml)) {
                val b = m.groupValues[1]
                val name = tag(b, "NAME") ?: continue
                val path = "/" + (tag(b, "FPATH") ?: continue).replace(Regex("^[A-Za-z]:"), "").replace('\\', '/').trimStart('/')
                val attr = tag(b, "ATTR")?.toIntOrNull() ?: 0
                Clip.parse(name, path, tag(b, "SIZE")?.toLongOrNull() ?: 0, attr == 33)?.let { out += it }
            }
            if (out.isNotEmpty() || xml.contains("LIST", true)) return out
        } catch (_: Exception) {}
        // Fallback: the plain folder listings.
        val re = Regex("<a href=\"([^\"]+\\.MP4)\"><b>([^<]+)</b></a><td align=right>\\s*([\\d.]+)\\s*([KMGT]?B)", RegexOption.IGNORE_CASE)
        for (dir in listOf("/DCIM/Movie", "/DCIM/Movie/Parking", "/DCIM/Movie/RO")) {
            val html = try { get(dir, 30000) } catch (_: Exception) { continue }
            for (m in re.findAll(html)) {
                val mult = when (m.groupValues[4].uppercase()) { "KB" -> 1L shl 10; "MB" -> 1L shl 20; "GB" -> 1L shl 30; else -> 1L }
                Clip.parse(m.groupValues[2], m.groupValues[1], (m.groupValues[3].toDouble() * mult).toLong(), dir.endsWith("/RO"))?.let { out += it }
            }
        }
        return out
    }

    /** Small preview picture the camera keeps inside each clip. */
    fun thumb(path: String): ByteArray? = lock.withLock {
        val con = open("$path?custom=1&cmd=4001", 8000)
        try {
            if (con.responseCode != 200) { Log.add("Thumb $path -> ${con.responseCode}"); return null }
            val head = ByteArray(16)
            val bytes = con.inputStream.use { input ->
                val n = input.read(head)
                if (n < 2 || head[0] != 0xFF.toByte() || head[1] != 0xD8.toByte()) {
                    Log.add("Thumb $path: not a picture (${con.contentType}, ${con.contentLengthLong} bytes, starts ${head.take(maxOf(n, 0)).joinToString(" ") { "%02x".format(it) }})")
                    return null
                }
                head.copyOf(n) + input.readBytes()
            }
            bytes
        } finally { con.disconnect() }
    }

    fun delete(path: String): Boolean = try {
        val r = cmd(4003, str = path)
        tag(r, "Status") == "0"
    } catch (_: Exception) { false }

    fun freeBytes(): Long? = try { tag(cmd(3017), "Value")?.toLongOrNull() } catch (_: Exception) { null }

    /** Current value of every setting: cmd -> value. */
    fun status(): Map<Int, Int> = try {
        Regex("<Cmd>(\\d+)</Cmd>\\s*<Status>(-?\\d+)</Status>").findAll(cmd(3014))
            .associate { it.groupValues[1].toInt() to it.groupValues[2].toInt() }
    } catch (_: Exception) { emptyMap() }

    /** Change one setting and read it back. */
    fun set(id: Int, value: Int): Boolean {
        try { cmd(id, par = value) } catch (_: Exception) { return false }
        repeat(3) {
            Thread.sleep(400)
            if (status()[id] == value) return true
        }
        return false
    }

    /** Opens a clip for reading. Caller must hold [lock] and close the stream. */
    fun stream(path: String, from: Long = 0): Pair<HttpURLConnection, InputStream> {
        val con = open(path, 30000)
        if (from > 0) con.setRequestProperty("Range", "bytes=$from-")
        return con to con.inputStream
    }
}
