package com.example

import android.app.Application
import android.content.ComponentCallbacks2
import com.example.audio.AudioFxManager
import com.example.data.db.RadioDatabase
import com.example.data.network.RadioRepository
import com.example.service.PlaybackPersistence
import com.example.service.PlaybackStateHolder

class NightbandApp : Application(), ComponentCallbacks2 {

    lateinit var database: RadioDatabase
        private set

    lateinit var repository: RadioRepository
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        database = RadioDatabase.getInstance(this)
        repository = RadioRepository(database)
        AudioFxManager.init(this)
        PlaybackStateHolder.updateAdaptiveStatus(mode = PlaybackPersistence.loadAdaptiveMode(this))
        PlaybackStateHolder.updateEngineMode(PlaybackPersistence.loadEngineMode(this))
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW || level == TRIM_MEMORY_UI_HIDDEN) {
            if (::repository.isInitialized) {
                repository.trimCaches()
            }
        }
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onLowMemory() {
        super.onLowMemory()
        if (::repository.isInitialized) {
            repository.trimCaches()
        }
    }

    companion object {
        lateinit var instance: NightbandApp
            private set
    }
}
