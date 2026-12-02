package com.example.ui.screens

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.NightbandApp
import com.example.audio.BatteryMonitor
import com.example.service.AdaptiveBitrateMode
import com.example.service.AppThemeMode
import com.example.service.PlaybackStateHolder
import com.example.service.StreamEngineMode
import com.example.ui.RadioViewModel
import com.example.ui.components.DotMatrixEmblem
import com.example.ui.theme.*
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatusScreen(
    viewModel: RadioViewModel,
    onShowMessage: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val status by BatteryMonitor.status.collectAsStateWithLifecycle()
    val playbackState by PlaybackStateHolder.playbackState.collectAsStateWithLifecycle()
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val totalCount by viewModel.totalStationCount.collectAsStateWithLifecycle()
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var showSyncSheet by remember { mutableStateOf(false) }
    var showTelemetryDetails by remember { mutableStateOf(false) }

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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
    ) {
        Spacer(modifier = Modifier.height(10.dp))

        // Header: Dot-matrix icon beside stacked PREFERENCES / Settings
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            DotMatrixEmblem(modifier = Modifier.size(44.dp))
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "PREFERENCES",
                    style = MaterialTheme.typography.labelMedium,
                    color = WarmGold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "Settings",
                    style = MaterialTheme.typography.headlineLarge,
                    color = NightOnCanvas,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // 1. APPEARANCE (Theme Mode: Light | Dark | OLED — Typography intentionally hidden)
        SettingsGroupCard(title = "APPEARANCE") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Theme Mode",
                    style = MaterialTheme.typography.bodyLarge,
                    color = NightOnCanvas
                )
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = NightSurfaceElevated
                ) {
                    Row(modifier = Modifier.padding(3.dp)) {
                        AppThemeMode.entries.forEach { mode ->
                            val selected = mode == themeMode
                            Surface(
                                shape = RoundedCornerShape(15.dp),
                                color = if (selected) WarmGold else Color.Transparent,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(15.dp))
                                    .clickable {
                                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                        viewModel.setThemeMode(mode)
                                    }
                                    .testTag("theme_mode_${mode.name.lowercase()}")
                            ) {
                                Text(
                                    text = mode.label,
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (selected) NightOnAccent else NightOnSurfaceMuted,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // 2. STREAMING & BACKGROUND
        SettingsGroupCard(title = "STREAMING & BACKGROUND") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("playback_engine_card"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Playback Engine",
                        style = MaterialTheme.typography.bodyLarge,
                        color = NightOnCanvas
                    )
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = WarmGoldSoft
                    ) {
                        Text(
                            text = playbackState.engineMode.shortLabel,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = WarmGold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StreamEngineMode.entries.forEach { mode ->
                        val selected = playbackState.engineMode == mode
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (selected) WarmGoldSoft else NightSurfaceElevated,
                            border = BorderStroke(
                                if (selected) 1.dp else 0.75.dp,
                                if (selected) WarmGold else NightOutline
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 44.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .clickable {
                                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                    viewModel.setStreamEngineMode(mode)
                                }
                                .testTag("engine_mode_${mode.name.lowercase()}")
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    text = when (mode) {
                                        StreamEngineMode.EXOPLAYER_OKHTTP -> "Exo+OkHttp"
                                        StreamEngineMode.AUTO_AOSP -> "Auto"
                                        StreamEngineMode.AOSP_MEDIA_PLAYER -> "AOSP Direct"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (selected) WarmGold else NightOnSurfaceMuted,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = NightOutline, thickness = 0.75.dp)

            var resilientBeta by remember {
                mutableStateOf(com.example.service.PlaybackPersistence.isResilientBetaEnabled(context))
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Resilient Playback (BETA)",
                        style = MaterialTheme.typography.bodyLarge,
                        color = NightOnCanvas
                    )
                    Text(
                        text = "High-perf Wi-Fi lock, longer in-place stream retries, auto-resume after audio focus loss. Applies on next playback start.",
                        style = MaterialTheme.typography.labelSmall,
                        color = NightOnSurfaceMuted
                    )
                }
                Switch(
                    checked = resilientBeta,
                    onCheckedChange = { enabled ->
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        resilientBeta = enabled
                        com.example.service.PlaybackPersistence.setResilientBetaEnabled(context, enabled)
                    },
                    modifier = Modifier.testTag("resilient_beta_switch")
                )
            }

            HorizontalDivider(color = NightOutline, thickness = 0.75.dp)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Preload Cushion",
                    style = MaterialTheme.typography.bodyLarge,
                    color = NightOnCanvas
                )
                Text(
                    text = playbackState.bufferHealthText.ifBlank { "12s Silent Buffer" },
                    style = MaterialTheme.typography.labelMedium,
                    color = NightOnSurfaceMuted
                )
            }

            HorizontalDivider(color = NightOutline, thickness = 0.75.dp)

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Stream Quality Guard",
                        style = MaterialTheme.typography.bodyLarge,
                        color = NightOnCanvas
                    )
                    Text(
                        text = playbackState.adaptiveMode.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = NightOnSurfaceMuted
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AdaptiveBitrateMode.entries.forEach { mode ->
                        val selected = playbackState.adaptiveMode == mode
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (selected) WarmGoldSoft else NightSurfaceElevated,
                            border = BorderStroke(
                                if (selected) 1.dp else 0.75.dp,
                                if (selected) WarmGold else NightOutline
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 40.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .clickable {
                                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                    viewModel.setAdaptiveBitrateMode(mode)
                                }
                                .testTag("settings_abr_${mode.name.lowercase()}")
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    text = mode.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (selected) WarmGold else NightOnSurfaceMuted,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = NightOutline, thickness = 0.75.dp)

            // Background Survival
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable {
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        openBatteryOptimizationSettings(context)
                    }
                    .padding(vertical = 4.dp)
                    .testTag("battery_survival_card"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Background Survival",
                        style = MaterialTheme.typography.bodyLarge,
                        color = NightOnCanvas
                    )
                    Text(
                        text = if (status.isBatteryOptimizationIgnored) {
                            "Unrestricted for screen-off playback"
                        } else {
                            "Tap to allow unrestricted background battery"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = NightOnSurfaceMuted
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (status.isBatteryOptimizationIgnored) {
                        NightSuccess.copy(alpha = 0.18f)
                    } else {
                        WarmGoldSoft
                    },
                    modifier = Modifier.testTag("battery_optimization_button")
                ) {
                    Text(
                        text = if (status.isBatteryOptimizationIgnored) "UNRESTRICTED" else "STANDARD",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = if (status.isBatteryOptimizationIgnored) NightSuccess else WarmGold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }

            HorizontalDivider(color = NightOutline, thickness = 0.75.dp)

            // Unrestricted Data
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable {
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        openUnrestrictedDataSettings(context)
                    }
                    .padding(vertical = 4.dp)
                    .testTag("unrestricted_data_card"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Unrestricted Data",
                        style = MaterialTheme.typography.bodyLarge,
                        color = NightOnCanvas
                    )
                    Text(
                        text = if (status.isBackgroundDataUnrestricted) {
                            "Allowed under Data Saver"
                        } else {
                            "Tap to open mobile data usage settings"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = NightOnSurfaceMuted
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (status.isBackgroundDataUnrestricted) {
                        NightSuccess.copy(alpha = 0.18f)
                    } else {
                        NightError.copy(alpha = 0.18f)
                    },
                    modifier = Modifier.testTag("unrestricted_data_button")
                ) {
                    Text(
                        text = if (status.isBackgroundDataUnrestricted) "UNRESTRICTED" else "RESTRICTED",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = if (status.isBackgroundDataUnrestricted) NightSuccess else NightError,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }

            if (!notificationsGranted) {
                HorizontalDivider(color = NightOutline, thickness = 0.75.dp)
                OutlinedButton(
                    onClick = {
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        openNotificationSettings(context)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 46.dp)
                        .testTag("enable_notifications_button"),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(0.75.dp, WarmGoldBorder),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = WarmGold)
                ) {
                    Icon(Icons.Outlined.NotificationsActive, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Enable Media Notification")
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // 3. LIBRARY & TELEMETRY
        SettingsGroupCard(title = "LIBRARY & TELEMETRY") {
            // Sync Stations -> opens SyncScreen bottom sheet
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable {
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        showSyncSheet = true
                    }
                    .padding(vertical = 4.dp)
                    .testTag("settings_sync_row"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Icon(
                        imageVector = Icons.Outlined.CloudSync,
                        contentDescription = null,
                        tint = WarmGold,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Sync Stations",
                        style = MaterialTheme.typography.bodyLarge,
                        color = NightOnCanvas
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "$totalCount cached",
                        style = MaterialTheme.typography.labelMedium,
                        color = NightOnSurfaceMuted
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Outlined.ChevronRight,
                        contentDescription = "Open station sync",
                        tint = NightOnSurfaceMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            HorizontalDivider(color = NightOutline, thickness = 0.75.dp)

            // System Telemetry & Log expandable row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable {
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        showTelemetryDetails = !showTelemetryDetails
                    }
                    .padding(vertical = 4.dp)
                    .testTag("settings_telemetry_row"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Icon(
                        imageVector = Icons.Outlined.Memory,
                        contentDescription = null,
                        tint = WarmGold,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "System Telemetry & Log",
                        style = MaterialTheme.typography.bodyLarge,
                        color = NightOnCanvas
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "${status.heapUsedMb} / ${status.baselineBudgetMb} MB RAM",
                        style = MaterialTheme.typography.labelMedium,
                        color = budgetColor
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = if (showTelemetryDetails) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        contentDescription = "Toggle telemetry details",
                        tint = NightOnSurfaceMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            AnimatedVisibility(visible = showTelemetryDetails) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // 128MB RAM progress gauge
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = NightSurfaceElevated
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "128MB RAM Baseline",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = NightOnCanvas
                                )
                                Text(
                                    text = "${status.heapUsedMb} MB · Native ${status.nativeHeapMb} MB",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = NightOnSurfaceMuted
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            LinearProgressIndicator(
                                progress = { ramFraction },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(7.dp),
                                color = budgetColor,
                                trackColor = NightOutline
                            )
                        }
                    }

                    // Battery & Screen-Off telemetry metrics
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

                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = NightSurfaceElevated
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Outlined.BatteryChargingFull,
                                    contentDescription = null,
                                    tint = WarmGold,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Live Power & Stream Telemetry",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = NightOnCanvas
                                )
                            }
                            HorizontalDivider(color = NightOutline, thickness = 0.75.dp)
                            StatusRow("Real-Time Drain Rate", status.drainRateText)
                            StatusRow("Charge & Power", "${status.batteryPct}% · ${if (status.isCharging) "Charging" else "Battery"} · ${status.batteryTempCelsius}°C")
                            StatusRow("Screen-Off Guard", guardValue, guardColor)
                            StatusRow("Active Engine", playbackState.activeEngineLabel, WarmGold)
                            StatusRow("Visualizer Throttle", "30 FPS (33ms · 0-alloc)")
                        }
                    }

                    if (playbackState.screenOffEvents.isNotEmpty()) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            color = NightSurfaceElevated
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Outlined.History,
                                        contentDescription = null,
                                        tint = WarmGold,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Playback & Screen-Off Log",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = NightOnCanvas
                                    )
                                }
                                HorizontalDivider(color = NightOutline, thickness = 0.75.dp)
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
                }
            }

            HorizontalDivider(color = NightOutline, thickness = 0.75.dp)

            // Trim Caches row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable {
                        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        (context.applicationContext as? NightbandApp)?.repository?.trimCaches()
                        val updated = BatteryMonitor.updateMetrics(context, isAudioPlaying = playbackState.isPlaying)
                        onShowMessage("Caches trimmed · ${updated.heapUsedMb} MB RAM in use")
                    }
                    .padding(vertical = 4.dp)
                    .testTag("settings_trim_caches_row"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Icon(
                        imageVector = Icons.Outlined.CleaningServices,
                        contentDescription = null,
                        tint = WarmGold,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Trim Caches",
                        style = MaterialTheme.typography.bodyLarge,
                        color = NightOnCanvas
                    )
                }
                Text(
                    text = "Free Room & HTTP buffers",
                    style = MaterialTheme.typography.labelMedium,
                    color = WarmGold
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
    }

    if (showSyncSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSyncSheet = false },
            containerColor = NightCanvas,
            dragHandle = {
                BottomSheetDefaults.DragHandle(color = NightOutline)
            }
        ) {
            Box(modifier = Modifier.navigationBarsPadding()) {
                SyncScreen(viewModel = viewModel)
            }
        }
    }
}

@Composable
private fun SettingsGroupCard(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = NightSurface,
        border = BorderStroke(0.75.dp, NightOutline)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = NightOnSurfaceMuted
            )
            content()
        }
    }
}

private fun openUnrestrictedDataSettings(context: Context) {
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

private fun openBatteryOptimizationSettings(context: Context) {
    val packageUri = Uri.parse("package:${context.packageName}")
    val intents = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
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

private fun openNotificationSettings(context: Context) {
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
            style = MaterialTheme.typography.bodySmall,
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
