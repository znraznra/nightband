package com.example.service

import android.content.Context
import com.example.data.db.StationEntity

/**
 * Ultra-lightweight SharedPreferences store for the active/last station so the
 * Home Screen widget, lock-screen resumption, and START_STICKY recovery work
 * instantaneously without querying Room or holding large objects in RAM.
 */
object PlaybackPersistence {
    private const val PREFS_NAME = "nightband_playback_prefs"
    private const val KEY_UUID = "last_uuid"
    private const val KEY_NAME = "last_name"
    private const val KEY_URL = "last_url"
    private const val KEY_URL_RESOLVED = "last_url_resolved"
    private const val KEY_COUNTRY = "last_country"
    private const val KEY_CODEC = "last_codec"
    private const val KEY_BITRATE = "last_bitrate"
    private const val KEY_WAS_PLAYING = "was_playing"

    fun saveStation(context: Context, station: StationEntity) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_UUID, station.stationuuid)
            .putString(KEY_NAME, station.name)
            .putString(KEY_URL, station.url)
            .putString(KEY_URL_RESOLVED, station.urlResolved)
            .putString(KEY_COUNTRY, station.country)
            .putString(KEY_CODEC, station.codec)
            .putInt(KEY_BITRATE, station.bitrate)
            .apply()
    }

    fun savePlayingIntent(context: Context, shouldPlay: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_WAS_PLAYING, shouldPlay)
            .apply()
    }

    fun wasPlaying(context: Context): Boolean {
        return context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_WAS_PLAYING, false)
    }

    fun loadLastStation(context: Context): StationEntity? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val uuid = prefs.getString(KEY_UUID, null) ?: return null
        val name = prefs.getString(KEY_NAME, null) ?: return null
        val url = prefs.getString(KEY_URL, null) ?: return null
        val resolved = prefs.getString(KEY_URL_RESOLVED, null) ?: url
        val country = prefs.getString(KEY_COUNTRY, "Global") ?: "Global"
        val codec = prefs.getString(KEY_CODEC, "MP3") ?: "MP3"
        val bitrate = prefs.getInt(KEY_BITRATE, 128)
        return StationEntity(
            stationuuid = uuid,
            name = name,
            url = url,
            urlResolved = resolved,
            tags = "",
            country = country,
            codec = codec,
            bitrate = bitrate
        )
    }
}
