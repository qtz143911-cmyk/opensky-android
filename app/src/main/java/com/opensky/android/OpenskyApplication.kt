package com.opensky.android

import android.app.Application
import com.opensky.android.storage.PreferencesStore

class OpenskyApplication : Application() {
    lateinit var prefs: PreferencesStore
        private set

    override fun onCreate() {
        super.onCreate()
        prefs = PreferencesStore(this)
    }
}
