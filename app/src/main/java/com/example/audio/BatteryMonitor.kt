package com.example.audio

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Debug
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class SystemStatus(
    val batteryPct: Int = 100,
    val isCharging: Boolean = false,
    val batteryTempCelsius: Float = 0f,
    val heapUsedMb: Long = 0L,
    val nativeHeapMb: Long = 0L,
    val baselineBudgetMb: Long = 128L,
    val deviceMaxHeapMb: Long = 128L
)

object BatteryMonitor {
    private val _status = MutableStateFlow(SystemStatus())
    val status: StateFlow<SystemStatus> = _status.asStateFlow()

    fun updateMetrics(context: Context) {
        val batteryStatus: Intent? = try {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        } catch (_: Exception) {
            null
        }

        val level = batteryStatus?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryStatus?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val batteryPct = if (level >= 0 && scale > 0) (level * 100) / scale else 100

        val statusInt = batteryStatus?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = statusInt == BatteryManager.BATTERY_STATUS_CHARGING ||
            statusInt == BatteryManager.BATTERY_STATUS_FULL

        val tempInt = batteryStatus?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        val tempCelsius = tempInt / 10f

        val runtime = Runtime.getRuntime()
        val usedMemoryBytes = runtime.totalMemory() - runtime.freeMemory()
        val usedMemoryMb = (usedMemoryBytes / (1024L * 1024L)).coerceAtLeast(1L)
        val nativeMb = Debug.getNativeHeapAllocatedSize() / (1024L * 1024L)
        val maxMemoryMb = (runtime.maxMemory() / (1024L * 1024L)).coerceAtLeast(128L)

        _status.value = SystemStatus(
            batteryPct = batteryPct,
            isCharging = isCharging,
            batteryTempCelsius = tempCelsius,
            heapUsedMb = usedMemoryMb,
            nativeHeapMb = nativeMb,
            baselineBudgetMb = 128L,
            deviceMaxHeapMb = maxMemoryMb
        )
    }
}
