package mt.marvin.dashcam

import android.app.Activity
import android.content.Context
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.UpdateAvailability

/** The Google Play version: Play itself downloads and installs, in its own screen over the app. Only runs when you tap the button. */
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
                    play.startUpdateFlow(info, a, AppUpdateOptions.newBuilder(AppUpdateType.IMMEDIATE).build())
                        .addOnFailureListener { button("Couldn't start the update. Try again") }
                }
            }
            .addOnFailureListener { button("Couldn't check. Try again") }
    }
}
