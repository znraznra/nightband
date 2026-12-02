package com.example.ui.screens

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.RadioViewModel
import com.example.ui.components.DotMatrixEmblem
import com.example.ui.theme.*

private data class SyncTier(
    val cap: Int,
    val title: String,
    val subtitle: String
)

private val syncTiers = listOf(
    SyncTier(1500, "1,500 Stations", "3 batches of 500 · Ultra-light footprint"),
    SyncTier(2500, "2,500 Stations", "5 batches of 500 · Balanced catalog"),
    SyncTier(4000, "4,000 Stations", "8 batches of 500 · Extended global index")
)

@Composable
fun SyncScreen(viewModel: RadioViewModel) {
    val syncState by viewModel.syncState.collectAsStateWithLifecycle()
    val syncProgress by viewModel.syncProgress.collectAsStateWithLifecycle()
    val isSyncing by viewModel.isSyncing.collectAsStateWithLifecycle()
    val totalCount by viewModel.totalStationCount.collectAsStateWithLifecycle()
    val view = LocalView.current

    var selectedCap by remember { mutableIntStateOf(1500) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.Transparent)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
    ) {
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            DotMatrixEmblem(modifier = Modifier.size(40.dp))
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "DIRECTORY SYNC",
                    style = MaterialTheme.typography.labelMedium,
                    color = WarmGold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "Radio Browser Index",
                    style = MaterialTheme.typography.headlineMedium,
                    color = NightOnCanvas,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Streams are synced in 500-item batches with multi-mirror failover while preserving your favorites and history.",
            style = MaterialTheme.typography.bodySmall,
            color = NightOnSurfaceMuted
        )

        Spacer(modifier = Modifier.height(16.dp))

        // Current Offline DB summary card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = NightSurface,
            border = BorderStroke(0.75.dp, NightOutline)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Offline Room Database",
                        style = MaterialTheme.typography.titleSmall,
                        color = NightOnCanvas
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Indexed SQLite · Zero-bloat schema",
                        style = MaterialTheme.typography.bodySmall,
                        color = NightOnSurfaceMuted
                    )
                }
                Text(
                    text = "$totalCount",
                    style = MaterialTheme.typography.headlineMedium,
                    color = WarmGold
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = "SELECT BATCH CAP",
            style = MaterialTheme.typography.labelMedium,
            color = NightOnSurfaceMuted
        )
        Spacer(modifier = Modifier.height(10.dp))

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            syncTiers.forEach { tier ->
                val selected = selectedCap == tier.cap
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !isSyncing) {
                            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            selectedCap = tier.cap
                        },
                    shape = RoundedCornerShape(16.dp),
                    color = if (selected) NightSurfaceElevated else NightSurface,
                    border = BorderStroke(
                        width = if (selected) 1.dp else 0.75.dp,
                        color = if (selected) WarmGoldBorder else NightOutline
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = tier.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = if (selected) WarmGold else NightOnCanvas
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = tier.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = NightOnSurfaceMuted
                            )
                        }
                        RadioButton(
                            selected = selected,
                            onClick = {
                                if (!isSyncing) {
                                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                    selectedCap = tier.cap
                                }
                            },
                            colors = RadioButtonDefaults.colors(
                                selectedColor = WarmGold,
                                unselectedColor = NightOnSurfaceMuted
                            )
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        if (isSyncing) {
            LinearProgressIndicator(
                progress = { syncProgress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp),
                color = WarmGold,
                trackColor = NightSurfaceElevated
            )
            Spacer(modifier = Modifier.height(12.dp))
        }

        Button(
            onClick = {
                view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                viewModel.syncStations(selectedCap)
            },
            enabled = !isSyncing,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = WarmGold,
                contentColor = NightOnAccent
            )
        ) {
            Icon(Icons.Outlined.CloudSync, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text(if (isSyncing) "Syncing 500-item batches…" else "Sync $selectedCap Stations")
        }

        Spacer(modifier = Modifier.height(10.dp))

        OutlinedButton(
            onClick = {
                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                viewModel.clearNonFavoriteCache()
            },
            enabled = !isSyncing && totalCount > 0,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, NightOutline),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = NightOnSurfaceMuted)
        ) {
            Icon(Icons.Outlined.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text("Purge Non-Favorite Cache")
        }

        if (!syncState.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(16.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = NightSurface
            ) {
                Text(
                    text = syncState!!,
                    style = MaterialTheme.typography.labelMedium,
                    color = WarmGold,
                    modifier = Modifier.padding(14.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
    }
}
