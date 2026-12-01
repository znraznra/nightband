package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.service.PlaybackStateHolder
import com.example.ui.RadioViewModel
import com.example.ui.components.StationCard
import com.example.ui.theme.*

@Composable
fun RecentScreen(
    viewModel: RadioViewModel,
    onShowMessage: (String) -> Unit
) {
    val recents by viewModel.recentStations.collectAsStateWithLifecycle()
    val playbackState by PlaybackStateHolder.playbackState.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(NightCanvas)
            .padding(horizontal = 16.dp)
    ) {
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "HISTORY",
            style = MaterialTheme.typography.labelMedium,
            color = WarmGold
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = "Recently Played",
            style = MaterialTheme.typography.headlineLarge,
            color = NightOnCanvas
        )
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
