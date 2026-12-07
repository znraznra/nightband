package com.example.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.example.MainActivity
import com.example.R
import com.example.audio.BatteryMonitor
import com.example.service.PlaybackPersistence
import com.example.service.PlaybackStateHolder
import com.example.service.RadioPlayerService

/**
 * Low-resource Home Screen widget rendering current station name, playback status,
 * and real-time battery drain rate via lightweight RemoteViews.
 */
class NightbandWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        for (appWidgetId in appWidgetIds) {
            updateSingleWidget(context, appWidgetManager, appWidgetId)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_WIDGET_TOGGLE -> {
                val state = PlaybackStateHolder.playbackState.value
                if (state.isPlaying || state.isBuffering) {
                    RadioPlayerService.togglePauseResume(context, isCurrentlyPlaying = true)
                } else {
                    val station = state.currentStation ?: PlaybackPersistence.loadLastStation(context)
                    if (station != null) {
                        PlaybackStateHolder.updateStation(station)
                        RadioPlayerService.playStream(
                            context = context,
                            url = station.urlResolved.ifBlank { station.url },
                            fallbackUrl = station.url,
                            name = station.name,
                            country = station.country
                        )
                    } else {
                        val openApp = Intent(context, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                        }
                        context.startActivity(openApp)
                    }
                }
                updateAllWidgets(context)
            }
            ACTION_WIDGET_REFRESH -> {
                updateAllWidgets(context)
            }
        }
    }

    companion object {
        const val ACTION_WIDGET_TOGGLE = "com.example.widget.ACTION_TOGGLE_PLAY"
        const val ACTION_WIDGET_REFRESH = "com.example.widget.ACTION_REFRESH"

        fun updateAllWidgets(context: Context) {
            val appContext = context.applicationContext
            val manager = AppWidgetManager.getInstance(appContext) ?: return
            val component = ComponentName(appContext, NightbandWidgetProvider::class.java)
            val ids = manager.getAppWidgetIds(component)
            if (ids.isNotEmpty()) {
                for (id in ids) {
                    updateSingleWidget(appContext, manager, id)
                }
            }
        }

        private fun updateSingleWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int
        ) {
            val state = PlaybackStateHolder.playbackState.value
            val station = state.currentStation ?: PlaybackPersistence.loadLastStation(context)
            val battery = BatteryMonitor.updateMetrics(context, isAudioPlaying = state.isPlaying)

            val stationName = station?.name ?: "Nightband Radio"
            val playStatusText = when {
                state.errorMessage != null -> "RECONNECTING"
                state.isBuffering -> "LOADING"
                state.isPlaying -> "LIVE · PLAYING"
                station != null -> "PAUSED"
                else -> "READY"
            }

            val drainDisplay = "${battery.drainRateText} · ${battery.batteryPct}%"

            val views = RemoteViews(context.packageName, R.layout.widget_nightband)
            views.setTextViewText(R.id.widget_station_name, stationName)
            views.setTextViewText(R.id.widget_play_status, playStatusText)
            views.setTextViewText(R.id.widget_battery_drain, drainDisplay)
            views.setImageViewResource(
                R.id.widget_toggle_button,
                if (state.isPlaying || state.isBuffering) {
                    android.R.drawable.ic_media_pause
                } else {
                    android.R.drawable.ic_media_play
                }
            )

            // Tap station container -> open Nightband app
            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val openAppPending = PendingIntent.getActivity(
                context,
                10,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_info_container, openAppPending)

            // Tap battery pill -> immediate drain rate refresh
            val refreshIntent = Intent(context, NightbandWidgetProvider::class.java).apply {
                action = ACTION_WIDGET_REFRESH
            }
            val refreshPending = PendingIntent.getBroadcast(
                context,
                11,
                refreshIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_battery_drain, refreshPending)

            // Tap play/pause button -> toggle playback directly
            val toggleIntent = Intent(context, NightbandWidgetProvider::class.java).apply {
                action = ACTION_WIDGET_TOGGLE
            }
            val togglePending = PendingIntent.getBroadcast(
                context,
                12,
                toggleIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_toggle_button, togglePending)

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }
}
