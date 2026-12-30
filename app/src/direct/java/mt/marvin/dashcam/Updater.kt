package mt.marvin.dashcam

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/** Checks the GitHub release for a newer build and installs it in place. Only runs when you tap the button. */
object Updater {
    private const val BASE = "https://github.com/Marv-Mic/dashcam/releases/download/dashcam-latest/"

    @Volatile var app: Context? = null

    /** The app is tied to the camera's Wi-Fi (no internet), so updates go out over a network that has internet. */
    private fun open(url: String): HttpURLConnection {
        val cm = app?.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        val net = cm?.allNetworks?.firstOrNull { n ->
            cm.getNetworkCapabilities(n)?.let {
                it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            } == true
        }
        val con = (if (net != null) net.openConnection(URL(url)) else URL(url).openConnection()) as HttpURLConnection
        con.instanceFollowRedirects = true
        con.connectTimeout = 10000
        con.readTimeout = 30000
        return con
    }

    fun current(c: Context): Long = c.packageManager.getPackageInfo(c.packageName, 0).longVersionCode

    private var newer: Long? = null

    /** First tap checks, second tap installs. button: puts a text on the update button. */
    fun tap(a: Activity, button: (String) -> Unit) {
        if (newer != null) {
            button("Downloading…")
            thread {
                try { install(a.applicationContext) } catch (e: Exception) {
                    Ui.toast(a, "Update failed: ${e.message}")
                    a.runOnUiThread { button("Update now") }
                }
            }
            return
        }
        button("Checking…")
        thread {
            val latest = latest()
            a.runOnUiThread {
                when {
                    latest == null -> button("Couldn't check. Try again")
                    latest > current(a) -> { newer = latest; button("Update now (build $latest)") }
                    else -> button("Up to date")
                }
            }
        }
    }

    /** Newest build number on GitHub, or null if it can't be read. */
    fun latest(): Long? = try {
        val con = open(BASE + "version.txt")
        try { con.inputStream.bufferedReader().use { it.readText().trim().toLong() } } finally { con.disconnect() }
    } catch (e: Exception) { null }

    /** Run in the background. Downloads the APK and hands it to Android's installer. */
    fun install(c: Context) {
        val installer = c.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(c.packageName)
        params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            val con = open(BASE + "dashcam.apk")
            try {
                con.inputStream.use { input ->
                    session.openWrite("app.apk", 0, -1).use { out ->
                        input.copyTo(out)
                        session.fsync(out)
                    }
                }
            } finally { con.disconnect() }
            val pi = PendingIntent.getBroadcast(c, 20, Intent(c, UpdateReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            session.commit(pi.intentSender)
        }
    }
}

/** Gets the installer's result; if Android wants a confirmation tap, shows it. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try { c.startActivity(confirm) } catch (_: Exception) {}
            }
            PackageInstaller.STATUS_SUCCESS -> Ui.toast(c, "Mazda 2 app updated")
            else -> Ui.toast(c, "Update failed: " + (i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "unknown"))
        }
    }
}
