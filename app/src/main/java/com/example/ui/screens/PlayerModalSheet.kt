package com.example.ui.screens

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.audio.SleepTimerManager
import com.example.service.PlaybackStateHolder
import com.example.ui.RadioViewModel
import com.example.ui.components.AudioVisualizerView
import com.example.ui.components.shareStationUrl
import com.example.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerModalSheet(
    viewModel: RadioViewModel,
    onDismiss: () -> Unit
) {
    val playbackState by PlaybackStateHolder.playbackState.collectAsStateWithLifecycle()
    val isTimerActive by SleepTimerManager.isTimerActive.collectAsStateWithLifecycle()
    val remainingTime by SleepTimerManager.remainingTimeMs.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val view = LocalView.current

    val station = playbackState.currentStation
    val isFadingOut = isTimerActive && remainingTime in 1L..30_000L

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = NightSurface,
        dragHandle = {
            BottomSheetDefaults.DragHandle(color = NightOutline)
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = WarmGoldSoft
            ) {
                Text(
                    text = when {
                        playbackState.errorMessage != null -> "SIGNAL INTERRUPTED"
                        playbackState.isBuffering -> "BUFFERING STREAM"
                        playbackState.isPlaying -> "ON AIR · LIVE"
                        else -> "PAUSED"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (playbackState.errorMessage != null) NightError else WarmGold,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = station?.name ?: "Unknown Station",
                style = MaterialTheme.typography.headlineMedium,
                color = NightOnCanvas,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = "${station?.country ?: "Global"} · ${station?.codec ?: "MP3"} · ${station?.bitrate ?: 128} kbps",
                style = MaterialTheme.typography.labelMedium,
                color = NightOnSurfaceMuted
            )

            if (playbackState.errorMessage != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = playbackState.errorMessage!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = NightError,
                    textAlign = TextAlign.Center
                )
            }

            Spacer(modifier = Modifier.height(24.dp))

            // 30 FPS zero-allocation Canvas visualizer
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = NightCanvas,
                border = BorderStroke(0.75.dp, NightOutline)
            ) {
                AudioVisualizerView(
                    isPlaying = playbackState.isPlaying,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 14.dp)
                        .height(68.dp)
                )
            }

            Spacer(modifier = Modifier.height(26.dp))

            // Primary Playback Controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (station != null) {
                    IconButton(
                        onClick = {
                            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                            viewModel.toggleFavorite(station)
                        },
                        modifier = Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(NightSurfaceElevated)
                    ) {
                        Icon(
                            imageVector = if (station.isFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                            contentDescription = "Toggle Favorite",
                            tint = if (station.isFavorite) WarmGold else NightOnSurfaceMuted
                        )
                    }
                }

                FilledIconButton(
                    onClick = {
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        viewModel.togglePlayPause()
                    },
                    modifier = Modifier.size(72.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = WarmGold,
                        contentColor = NightCanvas
                    )
                ) {
                    if (playbackState.isBuffering) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(28.dp),
                            color = NightCanvas,
                            strokeWidth = 3.dp
                        )
                    } else {
                        Icon(
                            imageVector = if (playbackState.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = if (playbackState.isPlaying) "Pause" else "Play",
                            modifier = Modifier.size(36.dp)
                        )
                    }
                }

                if (station != null) {
                    IconButton(
                        onClick = {
                            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            shareStationUrl(context, station.name, station.urlResolved.ifBlank { station.url })
                        },
                        modifier = Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(NightSurfaceElevated)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Share,
                            contentDescription = "Share Station URL",
                            tint = NightOnSurfaceMuted
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(26.dp))

            // Sleep Timer Panel
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = NightCanvas,
                border = BorderStroke(0.75.dp, NightOutline)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Outlined.Timer,
                                contentDescription = null,
                                tint = WarmGold,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Sleep Timer",
                                style = MaterialTheme.typography.titleSmall,
                                color = NightOnCanvas
                            )
                        }

                        if (isTimerActive) {
                            val mins = remainingTime / 1000 / 60
                            val secs = (remainingTime / 1000) % 60
                            Text(
                                text = if (isFadingOut) {
                                    "Fading out · ${secs}s"
                                } else {
                                    String.format("%02d:%02d", mins, secs)
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = WarmGold
                            )
                        } else {
                            Text(
                                text = "30s fade-out",
                                style = MaterialTheme.typography.labelSmall,
                                color = NightOnSurfaceMuted
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    if (isTimerActive) {
                        OutlinedButton(
                            onClick = {
                                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                SleepTimerManager.cancelTimer()
                            },
                            modifier = Modifier.fillMaxWidth(),
                            border = BorderStroke(1.dp, WarmGoldBorder),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = WarmGold)
                        ) {
                            Text("Cancel Sleep Timer")
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(15L, 30L, 45L, 60L).forEach { mins ->
                                OutlinedButton(
                                    onClick = {
                                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                        SleepTimerManager.startTimer(context, mins)
                                    },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                                    border = BorderStroke(0.75.dp, NightOutline),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = NightOnCanvas)
                                ) {
                                    Text("${mins}m", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(20.dp))
        }
    }
}
