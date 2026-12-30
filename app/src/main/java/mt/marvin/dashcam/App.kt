package mt.marvin.dashcam

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.view.View
import android.view.WindowInsets

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Log.open(this)
        if (applicationInfo.targetSdkVersion >= 35) registerActivityLifecycleCallbacks(Edges)
    }

    /** From Android 15 on, screens would otherwise run under the status bar, the buttons and the keyboard. */
    private object Edges : ActivityLifecycleCallbacks {
        override fun onActivityCreated(a: Activity, s: Bundle?) {
            a.findViewById<View>(android.R.id.content)?.setOnApplyWindowInsetsListener { v, i ->
                val b = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                v.setPadding(b.left, b.top, b.right, b.bottom)
                WindowInsets.CONSUMED
            }
        }
        override fun onActivityStarted(a: Activity) {}
        override fun onActivityResumed(a: Activity) {}
        override fun onActivityPaused(a: Activity) {}
        override fun onActivityStopped(a: Activity) {}
        override fun onActivitySaveInstanceState(a: Activity, s: Bundle) {}
        override fun onActivityDestroyed(a: Activity) {}
    }
}
