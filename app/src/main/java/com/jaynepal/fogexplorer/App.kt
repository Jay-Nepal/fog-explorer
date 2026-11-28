package com.jaynepal.fogexplorer

import android.app.Application
import org.maplibre.android.MapLibre

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        MapLibre.getInstance(this)
        Tracker.init(this)
    }
}
