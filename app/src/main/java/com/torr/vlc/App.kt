package com.torr.vlc

import android.app.Application
import com.torr.vlc.data.Prefs

class App : Application() {

    lateinit var prefs: Prefs
        private set

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
    }

    companion object {
        lateinit var instance: App
            private set
    }

    init {
        instance = this
    }
}
