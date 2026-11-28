package app.rose

import android.app.Application

class RoseApp : Application() {
    override fun onCreate() { super.onCreate(); Prefs.init(this) }
}
