package org.eaji.app

import android.app.Application

class EajiApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifs.createChannels(this)
    }
}
