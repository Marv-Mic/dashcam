package mt.marvin.dashcam

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.install.model.UpdateAvailability

/**
 * The Google Play version: checks for a newer build, then opens the app's Google Play page, where you tap Update.
 * Play's own update screen over the app got stuck on "Installing" twice (30 and 31 Dec 2026), so it isn't used. Only runs when you tap the button.
 */
object Updater {
    @Volatile var app: Context? = null

    fun current(c: Context): Long = c.packageManager.getPackageInfo(c.packageName, 0).longVersionCode

    /** button: puts a text on the update button. */
    fun tap(a: Activity, button: (String) -> Unit) {
        button("Checking…")
        val play = AppUpdateManagerFactory.create(a)
        play.appUpdateInfo
            .addOnSuccessListener { info ->
                val now = info.updateAvailability()
                if (now != UpdateAvailability.UPDATE_AVAILABLE && now != UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS) {
                    button("Up to date")
                } else {
                    button("Check for update")
                    openPlay(a)
                }
            }
            .addOnFailureListener { button("Couldn't check. Try again") }
    }

    private fun openPlay(a: Activity) {
        val page = "details?id=${a.packageName}"
        try { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://$page")).setPackage("com.android.vending").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (_: android.content.ActivityNotFoundException) { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/$page"))) }
    }
}
