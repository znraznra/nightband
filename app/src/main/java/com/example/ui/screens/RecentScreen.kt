package com.example.ui.screens

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.service.PlaybackStateHolder
import com.example.ui.RadioViewModel
import com.example.ui.components.DotMatrixEmblem
import com.example.ui.components.StationCard
import com.example.ui.theme.*

@Composable
fun RecentScreen(
    viewModel: RadioViewModel,
    onShowMessage: (String) -> Unit,
    onOpenSettings: () -> Unit = {}
) {
    val recents by viewModel.recentStations.collectAsStateWithLifecycle()
    val playbackState by PlaybackStateHolder.playbackState.collectAsStateWithLifecycle()
    val view = LocalView.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .padding(horizontal = 16.dp)
    ) {
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                DotMatrixEmblem(modifier = Modifier.size(44.dp))
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "RECENT",
                        style = MaterialTheme.typography.labelMedium,
                        color = WarmGold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "History",
                        style = MaterialTheme.typography.headlineLarge,
                        color = NightOnCanvas,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            Surface(
                shape = CircleShape,
                color = NightSurface,
                border = BorderStroke(0.75.dp, NightOutline),
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .clickable {
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        onOpenSettings()
                    }
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.Settings,
                        contentDescription = "Settings",
                        tint = NightOnCanvas,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(16.dp))

        if (recents.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(24.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(CircleShape)
                            .background(NightSurface),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.History,
                            contentDescription = null,
                            tint = WarmGold,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = "No listening history yet",
                        style = MaterialTheme.typography.titleMedium,
                        color = NightOnCanvas
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Stations you tune into will appear here for offline recall.",
                        style = MaterialTheme.typography.bodySmall,
                        color = NightOnSurfaceMuted
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(recents, key = { it.stationuuid }) { station ->
                    val isCurrent = playbackState.currentStation?.stationuuid == station.stationuuid
                    StationCard(
                        station = station,
                        isCurrentlyPlaying = isCurrent && playbackState.isPlaying,
                        isCurrentStation = isCurrent,
                        onPlay = {
                            if (isCurrent && playbackState.isPlaying) {
                                viewModel.togglePlayPause()
                            } else {
                                viewModel.playStation(station)
                            }
                        },
                        onFavorite = {
                            viewModel.toggleFavorite(station)
                        },
                        onShareFeedback = onShowMessage,
                        onDeleteCustom = {
                            viewModel.deleteCustomStation(station)
                        }
                    )
                }
            }
        }
    }
}
