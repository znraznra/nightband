package com.example.ui.screens

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.service.PlaybackStateHolder
import com.example.ui.RadioViewModel
import com.example.ui.components.AddCustomStationDialog
import com.example.ui.components.DotMatrixEmblem
import com.example.ui.components.StationCard
import com.example.ui.theme.*

@Composable
fun FavoritesScreen(
    viewModel: RadioViewModel,
    onShowMessage: (String) -> Unit,
    onOpenSettings: () -> Unit = {}
) {
    val favorites by viewModel.favoriteStations.collectAsStateWithLifecycle()
    val playbackState by PlaybackStateHolder.playbackState.collectAsStateWithLifecycle()
    val view = LocalView.current
    var showAddCustomDialog by remember { mutableStateOf(false) }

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
                        text = "SAVED",
                        style = MaterialTheme.typography.labelMedium,
                        color = WarmGold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Favorites",
                        style = MaterialTheme.typography.headlineLarge,
                        color = NightOnCanvas,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = NightSurface,
                    border = BorderStroke(0.75.dp, NightOutline),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 38.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .clickable {
                            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            showAddCustomDialog = true
                        }
                        .testTag("favorites_add_custom_button")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = null,
                            tint = NightOnCanvas,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.action_add_custom_station),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = NightOnCanvas
                        )
                    }
                }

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
        }
        Spacer(modifier = Modifier.height(16.dp))

        if (favorites.isEmpty()) {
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
                            imageVector = Icons.Outlined.FavoriteBorder,
                            contentDescription = null,
                            tint = WarmGold,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = "No favorites saved yet",
                        style = MaterialTheme.typography.titleMedium,
                        color = NightOnCanvas
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Tap the heart, long-press any station, or add your own stream URL.",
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
                items(favorites, key = { it.stationuuid }) { station ->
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

    if (showAddCustomDialog) {
        AddCustomStationDialog(
            onDismiss = { showAddCustomDialog = false },
            onSubmit = { name, url, tags, addToFavorites, playImmediately, onError ->
                viewModel.addCustomStation(
                    name = name,
                    url = url,
                    tags = tags,
                    addToFavorites = addToFavorites,
                    playImmediately = playImmediately
                ) { result ->
                    result.onSuccess { created ->
                        showAddCustomDialog = false
                        onShowMessage("Added ${created.name}")
                    }.onFailure { err ->
                        onError(err.message ?: "Invalid stream URL")
                    }
                }
            }
        )
    }
}
