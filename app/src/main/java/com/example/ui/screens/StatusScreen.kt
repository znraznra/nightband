package com.example.ui.screens

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.NightbandApp
import com.example.audio.BatteryMonitor
import com.example.ui.theme.*
import kotlinx.coroutines.delay

@Composable
fun StatusScreen() {
    val context = LocalContext.current
    val status by BatteryMonitor.status.collectAsStateWithLifecycle()
    val view = LocalView.current

    LaunchedEffect(Unit) {
        while (true) {
            BatteryMonitor.updateMetrics(context)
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

        // Battery Telemetry Card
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
                        text = "Battery & Thermal",
                        style = MaterialTheme.typography.titleMedium,
                        color = NightOnCanvas
                    )
                }

                HorizontalDivider(color = NightOutline)

                StatusRow("Charge Level", "${status.batteryPct}%")
                StatusRow("Power State", if (status.isCharging) "Charging / AC" else "On Battery")
                StatusRow("Temperature", "${status.batteryTempCelsius} °C")
                StatusRow("Visualizer Frame Rate", "30 FPS (33ms throttle)")
                StatusRow("ExoPlayer Buffer Cap", "2 MB (Adaptive)")
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        Button(
            onClick = {
                view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                (context.applicationContext as? NightbandApp)?.repository?.trimCaches()
                System.gc()
                BatteryMonitor.updateMetrics(context)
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
            Text("Trim Caches & Collect Garbage")
        }

        Spacer(modifier = Modifier.height(24.dp))
    }
}

@Composable
fun StatusRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium, color = NightOnSurfaceMuted)
        Text(text = value, style = MaterialTheme.typography.labelMedium, color = NightOnCanvas)
    }
}
