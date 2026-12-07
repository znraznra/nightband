package com.example.audio

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs

data class SystemStatus(
    val batteryPct: Int = 100,
    val isCharging: Boolean = false,
    val batteryTempCelsius: Float = 0f,
    val drainMa: Int = 0,
    val powerWatts: Float = 0f,
    val drainPercentPerHour: Float = 0f,
    val drainRateText: String = "0 mA · Idle",
    val heapUsedMb: Long = 0L,
    val nativeHeapMb: Long = 0L,
    val baselineBudgetMb: Long = 128L,
    val deviceMaxHeapMb: Long = 128L,
    val isBatteryOptimizationIgnored: Boolean = false,
    val isBackgroundDataUnrestricted: Boolean = true,
    val restrictBackgroundStatus: Int = ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED
)

object BatteryMonitor {
    private val _status = MutableStateFlow(SystemStatus())
    val status: StateFlow<SystemStatus> = _status.asStateFlow()

    private var lastSamplePct: Int = -1
    private var lastSampleTimeMs: Long = 0L
    private var lastComputedPctPerHour: Float = 0f

    fun updateMetrics(context: Context, isAudioPlaying: Boolean = false): SystemStatus {
        val batteryIntent: Intent? = try {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        } catch (_: Exception) {
            null
        }

        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val batteryPct = if (level >= 0 && scale > 0) (level * 100) / scale else 100

        val statusInt = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = statusInt == BatteryManager.BATTERY_STATUS_CHARGING ||
            statusInt == BatteryManager.BATTERY_STATUS_FULL

        val tempInt = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        val tempCelsius = tempInt / 10f

        val voltageMv = batteryIntent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 3850) ?: 3850

        val batteryManager = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val rawCurrentUa = try {
            batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: Int.MIN_VALUE
        } catch (_: Exception) {
            Int.MIN_VALUE
        }

        // Normalize hardware current (some OEMs report mA instead of uA, or inverted sign)
        val absCurrentMa = if (rawCurrentUa != Int.MIN_VALUE && rawCurrentUa != 0) {
            val absVal = abs(rawCurrentUa)
            if (absVal > 10_000) absVal / 1000 else absVal
        } else {
            0
        }

        val signedMa = if (absCurrentMa > 0) {
            if (isCharging) absCurrentMa else -absCurrentMa
        } else {
            0
        }

        val watts = (absCurrentMa * voltageMv) / 1_000_000f

        // Track %/hr drain rate over elapsed time
        val nowMs = SystemClock.elapsedRealtime()
        if (lastSamplePct < 0) {
            lastSamplePct = batteryPct
            lastSampleTimeMs = nowMs
        } else if (batteryPct != lastSamplePct) {
            val elapsedHours = (nowMs - lastSampleTimeMs) / 3_600_000f
            if (elapsedHours > 0.005f) {
                lastComputedPctPerHour = (batteryPct - lastSamplePct) / elapsedHours
                lastSamplePct = batteryPct
                lastSampleTimeMs = nowMs
            }
        }

        val drainRateText = when {
            isCharging && absCurrentMa > 0 -> "+${absCurrentMa} mA · CHG"
            isCharging -> "Charging"
            absCurrentMa > 0 -> "-${absCurrentMa} mA (${String.format("%.1f", watts)}W)"
            lastComputedPctPerHour < -0.1f -> "${String.format("%.1f", lastComputedPctPerHour)}%/h"
            isAudioPlaying -> "~110 mA · Stream"
            else -> "0 mA · Idle"
        }

        val runtime = Runtime.getRuntime()
        val usedMemoryBytes = runtime.totalMemory() - runtime.freeMemory()
        val usedMemoryMb = (usedMemoryBytes / (1024L * 1024L)).coerceAtLeast(1L)
        val nativeMb = Debug.getNativeHeapAllocatedSize() / (1024L * 1024L)
        val maxMemoryMb = (runtime.maxMemory() / (1024L * 1024L)).coerceAtLeast(128L)

        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val ignoringOptimization = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            powerManager?.isIgnoringBatteryOptimizations(context.packageName) ?: false
        } else {
            true
        }

        val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val restrictStatus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && connectivityManager != null) {
            try {
                connectivityManager.restrictBackgroundStatus
            } catch (_: Exception) {
                ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED
            }
        } else {
            ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED
        }
        val backgroundDataUnrestricted =
            restrictStatus != ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED

        val updated = SystemStatus(
            batteryPct = batteryPct,
            isCharging = isCharging,
            batteryTempCelsius = tempCelsius,
            drainMa = signedMa,
            powerWatts = watts,
            drainPercentPerHour = lastComputedPctPerHour,
            drainRateText = drainRateText,
            heapUsedMb = usedMemoryMb,
            nativeHeapMb = nativeMb,
            baselineBudgetMb = 128L,
            deviceMaxHeapMb = maxMemoryMb,
            isBatteryOptimizationIgnored = ignoringOptimization,
            isBackgroundDataUnrestricted = backgroundDataUnrestricted,
            restrictBackgroundStatus = restrictStatus
        )
        _status.value = updated
        return updated
    }

    fun openBatteryWhitelistOrAppDetails(context: Context) {
        val packageUri = android.net.Uri.parse("package:${context.packageName}")
        val intents = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                val alreadyIgnored = pm?.isIgnoringBatteryOptimizations(context.packageName) == true
                if (!alreadyIgnored) {
                    add(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri))
                    add(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                } else {
                    add(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri))
                    add(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }
            add(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri))
        }
        launchFirstAvailable(context, intents)
    }

    fun openUnrestrictedDataSettings(context: Context) {
        val packageUri = android.net.Uri.parse("package:${context.packageName}")
        val intents = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                add(Intent(android.provider.Settings.ACTION_IGNORE_BACKGROUND_DATA_RESTRICTIONS_SETTINGS, packageUri))
            }
            add(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri))
        }
        launchFirstAvailable(context, intents)
    }

    private fun launchFirstAvailable(context: Context, intents: List<Intent>) {
        for (intent in intents) {
            try {
                if (context !is android.app.Activity) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                return
            } catch (_: Exception) {
            }
        }
    }
}
