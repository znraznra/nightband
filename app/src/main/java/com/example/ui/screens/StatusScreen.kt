package com.example.ui.screens

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.CellTower
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.NightbandApp
import com.example.R
import com.example.audio.BatteryMonitor
import com.example.service.PlaybackStateHolder
import com.example.service.StreamEngineMode
import com.example.ui.theme.*
import kotlinx.coroutines.delay

@Composable
fun StatusScreen(
    onEngineModeSelected: (StreamEngineMode) -> Unit = {}
) {
    val context = LocalContext.current
    val status by BatteryMonitor.status.collectAsStateWithLifecycle()
    val playbackState by PlaybackStateHolder.playbackState.collectAsStateWithLifecycle()
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                BatteryMonitor.updateMetrics(context, isAudioPlaying = playbackState.isPlaying)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(playbackState.isPlaying) {
        while (true) {
            BatteryMonitor.updateMetrics(context, isAudioPlaying = playbackState.isPlaying)
            delay(2000L)
        }
    }

    val ramFraction = (status.heapUsedMb.toFloat() / status.baselineBudgetMb.toFloat()).coerceIn(0f, 1f)
    val withinBudget = status.heapUsedMb <= status.baselineBudgetMb
    val budgetColor = if (withinBudget) NightSuccess else NightError

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(NightCanvas)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
    ) {
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "TELEMETRY",
            style = MaterialTheme.typography.labelMedium,
            color = WarmGold
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = "Power & Memory",
            style = MaterialTheme.typography.headlineLarge,
            color = NightOnCanvas
        )
        Spacer(modifier = Modifier.height(18.dp))

        // 128MB RAM Budget Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = NightSurface,
            border = BorderStroke(0.75.dp, NightOutline)
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Memory, contentDescription = null, tint = WarmGold)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "128MB RAM Baseline",
                            style = MaterialTheme.typography.titleMedium,
                            color = NightOnCanvas
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = budgetColor.copy(alpha = 0.16f)
                    ) {
                        Text(
                            text = if (withinBudget) "OPTIMAL" else "HIGH",
                            style = MaterialTheme.typography.labelSmall,
                            color = budgetColor,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom
                ) {
                    Text(
                        text = "${status.heapUsedMb} MB",
                        style = MaterialTheme.typography.headlineLarge,
                        color = WarmGold
                    )
                    Text(
                        text = "of ${status.baselineBudgetMb} MB target · Native ${status.nativeHeapMb} MB",
                        style = MaterialTheme.typography.labelSmall,
                        color = NightOnSurfaceMuted
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                LinearProgressIndicator(
                    progress = { ramFraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp),
                    color = budgetColor,
                    trackColor = NightSurfaceElevated
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Battery & Drain Telemetry Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = NightSurface,
            border = BorderStroke(0.75.dp, NightOutline)
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.BatteryChargingFull, contentDescription = null, tint = WarmGold)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Battery & Real-Time Drain",
                        style = MaterialTheme.typography.titleMedium,
                        color = NightOnCanvas
                    )
                }

                HorizontalDivider(color = NightOutline)

                val (guardValue, guardColor) = when {
                    playbackState.cpuWakeLockActive && playbackState.wifiLockActive ->
                        "CPU + Wi-Fi Locked" to NightSuccess
                    playbackState.cpuWakeLockActive ->
                        "CPU Locked" to WarmGold
                    playbackState.isPlaying || playbackState.isBuffering ->
                        "Unlocked" to NightError
                    else ->
                        "Standby (Paused)" to NightOnSurfaceMuted
                }

                val nm = context.getSystemService(NotificationManager::class.java)
                val notificationsEnabled = nm?.areNotificationsEnabled() ?: true
                val notificationsGranted = notificationsEnabled && if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) == PackageManager.PERMISSION_GRANTED
                } else {
                    true
                }

                StatusRow("Real-Time Drain Rate", status.drainRateText)
                StatusRow("Charge Level", "${status.batteryPct}%")
                StatusRow("Power State", if (status.isCharging) "Charging / AC" else "On Battery")
                StatusRow("Temperature", "${status.batteryTempCelsius} °C")
                StatusRow("Screen-Off Guard", guardValue, guardColor)
                StatusRow(
                    "Media Notification",
                    if (notificationsGranted) "Active" else "Blocked (Enable in App Info)",
                    if (notificationsGranted) NightSuccess else NightError
                )
                if (!notificationsGranted) {
                    OutlinedButton(
                        onClick = {
                            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            openNotificationSettings(context)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("enable_notifications_button"),
                        border = BorderStroke(0.75.dp, WarmGoldBorder),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = WarmGold)
                    ) {
                        Text("Enable Notification Settings")
                    }
                }
                StatusRow("Active Engine", playbackState.activeEngineLabel, WarmGold)
                StatusRow("Buffer Cushion", playbackState.bufferHealthText)
                StatusRow("Stream Quality Guard", playbackState.adaptiveMode.label)
                StatusRow("Visualizer Throttle", "30 FPS (33ms · 0-alloc)")
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Playback Engine Selector Card
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("playback_engine_card"),
            shape = RoundedCornerShape(16.dp),
            color = NightSurface,
            border = BorderStroke(0.75.dp, NightOutline)
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.Tune, contentDescription = null, tint = WarmGold)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.playback_engine_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = NightOnCanvas
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = WarmGoldSoft
                    ) {
                        Text(
                            text = playbackState.engineMode.shortLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = WarmGold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.playback_engine_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = NightOnSurfaceMuted
                )

                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StreamEngineMode.entries.forEach { mode ->
                        val selected = playbackState.engineMode == mode
                        OutlinedButton(
                            onClick = {
                                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                onEngineModeSelected(mode)
                            },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("engine_mode_${mode.name.lowercase()}"),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                            border = BorderStroke(
                                if (selected) 1.25.dp else 0.75.dp,
                                if (selected) WarmGold else NightOutline
                            ),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (selected) WarmGoldSoft else NightSurfaceElevated,
                                contentColor = if (selected) WarmGold else NightOnSurfaceMuted
                            )
                        ) {
                            Text(
                                text = when (mode) {
                                    StreamEngineMode.AUTO_AOSP -> "Auto\n(AOSP)"
                                    StreamEngineMode.EXOPLAYER_OKHTTP -> "ExoPlayer\nOkHttp"
                                    StreamEngineMode.AOSP_MEDIA_PLAYER -> "AOSP\nDirect"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Guided Card 1: Unrestricted Background Data Access
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("unrestricted_data_card"),
            shape = RoundedCornerShape(16.dp),
            color = NightSurface,
            border = BorderStroke(
                0.75.dp,
                if (status.isBackgroundDataUnrestricted) NightOutline else WarmGoldBorder
            )
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.CellTower, contentDescription = null, tint = WarmGold)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.unrestricted_data_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = NightOnCanvas
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (status.isBackgroundDataUnrestricted) {
                            NightSuccess.copy(alpha = 0.16f)
                        } else {
                            NightError.copy(alpha = 0.16f)
                        }
                    ) {
                        Text(
                            text = if (status.isBackgroundDataUnrestricted) "UNRESTRICTED" else "RESTRICTED",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (status.isBackgroundDataUnrestricted) NightSuccess else NightError,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.unrestricted_data_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = NightOnSurfaceMuted
                )

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = {
                            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            openUnrestrictedDataSettings(context)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("unrestricted_data_button"),
                        border = BorderStroke(
                            0.75.dp,
                            if (status.isBackgroundDataUnrestricted) NightOutline else WarmGoldBorder
                        ),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = WarmGold)
                    ) {
                        Text(stringResource(R.string.unrestricted_data_action))
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Guided Card 2: Background Battery Survival
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("battery_survival_card"),
            shape = RoundedCornerShape(16.dp),
            color = NightSurface,
            border = BorderStroke(
                0.75.dp,
                if (status.isBatteryOptimizationIgnored) NightOutline else WarmGoldBorder
            )
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.Shield, contentDescription = null, tint = WarmGold)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Background Survival",
                            style = MaterialTheme.typography.titleMedium,
                            color = NightOnCanvas
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (status.isBatteryOptimizationIgnored) {
                            NightSuccess.copy(alpha = 0.16f)
                        } else {
                            WarmGoldSoft
                        }
                    ) {
                        Text(
                            text = if (status.isBatteryOptimizationIgnored) "UNRESTRICTED" else "STANDARD",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (status.isBatteryOptimizationIgnored) NightSuccess else WarmGold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "For uninterrupted screen-off playback on aggressive OEM devices, set Nightband battery usage to Unrestricted.",
                    style = MaterialTheme.typography.bodySmall,
                    color = NightOnSurfaceMuted
                )

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = {
                            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            openBatteryOptimizationSettings(context)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("battery_optimization_button"),
                        border = BorderStroke(
                            0.75.dp,
                            if (status.isBatteryOptimizationIgnored) NightOutline else WarmGoldBorder
                        ),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = WarmGold)
                    ) {
                        Text(
                            if (status.isBatteryOptimizationIgnored) {
                                "Manage Battery Optimization Settings"
                            } else {
                                "Open Battery Optimization Settings"
                            }
                        )
                    }
                }
            }
        }

        if (playbackState.screenOffEvents.isNotEmpty()) {
            Spacer(modifier = Modifier.height(14.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = NightSurface,
                border = BorderStroke(0.75.dp, NightOutline)
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.History, contentDescription = null, tint = WarmGold)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Playback & Screen-Off Log",
                            style = MaterialTheme.typography.titleMedium,
                            color = NightOnCanvas
                        )
                    }
                    HorizontalDivider(color = NightOutline)
                    playbackState.screenOffEvents.forEach { entry ->
                        Text(
                            text = entry,
                            style = MaterialTheme.typography.bodySmall,
                            color = NightOnSurfaceMuted
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(18.dp))

        Button(
            onClick = {
                view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                (context.applicationContext as? NightbandApp)?.repository?.trimCaches()
                BatteryMonitor.updateMetrics(context, isAudioPlaying = playbackState.isPlaying)
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = NightSurfaceElevated,
                contentColor = WarmGold
            ),
            border = BorderStroke(1.dp, WarmGoldBorder)
        ) {
            Icon(Icons.Outlined.CleaningServices, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text("Trim Room & Network Caches")
        }

        Spacer(modifier = Modifier.height(24.dp))
    }
}

private fun openUnrestrictedDataSettings(context: android.content.Context) {
    val packageUri = Uri.parse("package:${context.packageName}")
    val intents = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            add(Intent(Settings.ACTION_IGNORE_BACKGROUND_DATA_RESTRICTIONS_SETTINGS, packageUri))
        }
        add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri))
    }
    for (intent in intents) {
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            return
        } catch (_: Exception) {
        }
    }
}

private fun openBatteryOptimizationSettings(context: android.content.Context) {
    val packageUri = Uri.parse("package:${context.packageName}")
    val intents = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = context.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
            if (pm?.isIgnoringBatteryOptimizations(context.packageName) == false) {
                add(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri))
            }
            add(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
        add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri))
    }
    for (intent in intents) {
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            return
        } catch (_: Exception) {
        }
    }
}

private fun openNotificationSettings(context: android.content.Context) {
    val packageUri = Uri.parse("package:${context.packageName}")
    val intents = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            add(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                }
            )
        }
        add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri))
    }
    for (intent in intents) {
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            return
        } catch (_: Exception) {
        }
    }
}

@Composable
fun StatusRow(label: String, value: String, valueColor: Color = NightOnCanvas) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = NightOnSurfaceMuted,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = valueColor,
            textAlign = TextAlign.End
        )
    }
}
