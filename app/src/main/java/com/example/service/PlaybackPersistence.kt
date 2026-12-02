package com.example.service

import android.content.Context
import com.example.data.db.StationEntity

enum class AdaptiveBitrateMode(val label: String) {
    AUTO("Auto ABR"),
    LOW_BANDWIDTH("Low-BW 32k"),
    HIGH_QUALITY("HQ Only")
}

enum class StreamEngineMode(val label: String, val shortLabel: String) {
    EXOPLAYER_OKHTTP("ExoPlayer + OkHttp", "EXOPLAYER"),
    AUTO_AOSP("Auto (AOSP + Exo)", "AUTO AOSP"),
    AOSP_MEDIA_PLAYER("AOSP Direct", "AOSP DIRECT")
}

enum class AppThemeMode(val label: String) {
    LIGHT("Light"),
    DARK("Dark"),
    OLED("OLED")
}

/**
 * Ultra-lightweight SharedPreferences store for the active/last station so the
 * Home Screen widget, lock-screen resumption, adaptive mode, and START_STICKY recovery
 * work instantaneously without querying Room or holding large objects in RAM.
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
    private const val KEY_ADAPTIVE_MODE = "adaptive_mode"
    private const val KEY_ENGINE_MODE = "stream_engine_mode_v4"
    private const val KEY_RESILIENT_BETA = "resilient_playback_beta"
    private const val KEY_THEME_MODE = "app_theme_mode"
    private const val KEY_BANNER_DISMISSED = "restriction_banner_dismissed"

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

    fun saveAdaptiveMode(context: Context, mode: AdaptiveBitrateMode) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ADAPTIVE_MODE, mode.name)
            .apply()
    }

    fun loadAdaptiveMode(context: Context): AdaptiveBitrateMode {
        val raw = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_ADAPTIVE_MODE, AdaptiveBitrateMode.AUTO.name)
        return try {
            AdaptiveBitrateMode.valueOf(raw ?: AdaptiveBitrateMode.AUTO.name)
        } catch (_: Exception) {
            AdaptiveBitrateMode.AUTO
        }
    }

    fun saveEngineMode(context: Context, mode: StreamEngineMode) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ENGINE_MODE, mode.name)
            .apply()
    }

    fun loadEngineMode(context: Context): StreamEngineMode {
        val raw = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_ENGINE_MODE, StreamEngineMode.EXOPLAYER_OKHTTP.name)
        return try {
            StreamEngineMode.valueOf(raw ?: StreamEngineMode.EXOPLAYER_OKHTTP.name)
        } catch (_: Exception) {
            StreamEngineMode.EXOPLAYER_OKHTTP
        }
    }

    /**
     * BETA: RadioDroid-style resilience (HIGH_PERF Wi-Fi lock, in-place load retries that wait out
     * offline gaps, and auto-resume after a short permanent audio focus loss). On by default for
     * beta builds, can be switched off from the Status screen to compare against the old behavior.
     * Takes effect the next time the player service is created.
     */
    fun isResilientBetaEnabled(context: Context): Boolean {
        return context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_RESILIENT_BETA, true)
    }

    fun setResilientBetaEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_RESILIENT_BETA, enabled)
            .apply()
    }

    fun setRestrictionBannerDismissed(context: Context, dismissed: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_BANNER_DISMISSED, dismissed)
            .apply()
    }

    fun isRestrictionBannerDismissed(context: Context): Boolean {
        return context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_BANNER_DISMISSED, false)
    }

    fun saveThemeMode(context: Context, mode: AppThemeMode) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_THEME_MODE, mode.name)
            .apply()
    }

    fun loadThemeMode(context: Context): AppThemeMode {
        val raw = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_THEME_MODE, AppThemeMode.DARK.name)
        return try {
            AppThemeMode.valueOf(raw ?: AppThemeMode.DARK.name)
        } catch (_: Exception) {
            AppThemeMode.DARK
        }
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
