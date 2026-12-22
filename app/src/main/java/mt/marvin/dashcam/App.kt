package mt.marvin.dashcam

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Log.open(this)
    }
}
