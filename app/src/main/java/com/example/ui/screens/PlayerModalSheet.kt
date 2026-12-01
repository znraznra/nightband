package com.example.ui.screens

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.audio.AudioFxManager
import com.example.audio.SleepTimerManager
import com.example.service.AdaptiveBitrateMode
import com.example.service.PlaybackStateHolder
import com.example.ui.RadioViewModel
import com.example.ui.components.AudioVisualizerView
import com.example.ui.components.EqualizerPanel
import com.example.ui.components.shareStationUrl
import com.example.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerModalSheet(
    viewModel: RadioViewModel,
    initialTab: Int = 0,
    onDismiss: () -> Unit
) {
    val playbackState by PlaybackStateHolder.playbackState.collectAsStateWithLifecycle()
    val fxState by AudioFxManager.state.collectAsStateWithLifecycle()
    val isTimerActive by SleepTimerManager.isTimerActive.collectAsStateWithLifecycle()
    val remainingTime by SleepTimerManager.remainingTimeMs.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val view = LocalView.current
    var selectedTab by remember(initialTab) { mutableStateOf(initialTab.coerceIn(0, 1)) }

    val station = playbackState.currentStation
    val isFadingOut = isTimerActive && remainingTime in 1L..30_000L
    val displayBitrate = when {
        playbackState.activeBitrateKbps > 0 -> playbackState.activeBitrateKbps
        station?.bitrate != null && station.bitrate > 0 -> station.bitrate
        else -> 128
    }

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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Segmented Switcher: Tuner | Equalizer
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = NightCanvas,
                border = BorderStroke(0.75.dp, NightOutline)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SheetTabPill(
                        label = stringResource(R.string.eq_tab_tuner),
                        selected = selectedTab == 0,
                        onClick = {
                            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            selectedTab = 0
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("sheet_tab_tuner")
                    )
                    SheetTabPill(
                        label = if (fxState.fxEnabled) {
                            "${stringResource(R.string.eq_tab_fx)} · ON"
                        } else {
                            stringResource(R.string.eq_tab_fx)
                        },
                        selected = selectedTab == 1,
                        onClick = {
                            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            selectedTab = 1
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("sheet_tab_equalizer")
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            if (selectedTab == 1) {
                EqualizerPanel(modifier = Modifier.fillMaxWidth())
                Spacer(modifier = Modifier.height(20.dp))
                return@Column
            }

            // Status Pill
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = WarmGoldSoft
            ) {
                Text(
                    text = when {
                        playbackState.errorMessage != null -> "SIGNAL INTERRUPTED"
                        playbackState.isBuffering -> "BUFFERING STREAM"
                        playbackState.isFallbackActive -> "LOW-BW FALLBACK · LIVE"
                        playbackState.isPlaying -> "ON AIR · LIVE"
                        else -> "PAUSED"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (playbackState.errorMessage != null) NightError else WarmGold,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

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
                text = "${station?.country ?: "Global"} · ${station?.codec ?: "MP3"} · $displayBitrate kbps",
                style = MaterialTheme.typography.labelMedium,
                color = NightOnSurfaceMuted
            )

            if (!playbackState.abrStatusNote.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = playbackState.abrStatusNote!!,
                        style = MaterialTheme.typography.labelSmall,
                        color = WarmGold
                    )
                    if (playbackState.isFallbackActive && playbackState.originalHqStation != null) {
                        Text(
                            text = stringResource(R.string.abr_restore_hq),
                            style = MaterialTheme.typography.labelSmall,
                            color = NightOnCanvas,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(NightSurfaceElevated)
                                .clickable {
                                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                    viewModel.restoreHqStream()
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                .testTag("restore_hq_button")
                        )
                    }
                }
            }

            if (playbackState.errorMessage != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = playbackState.errorMessage!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = NightError,
                    textAlign = TextAlign.Center
                )
            }

            Spacer(modifier = Modifier.height(20.dp))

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
                        .height(64.dp)
                )
            }

            Spacer(modifier = Modifier.height(22.dp))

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

                IconButton(
                    onClick = {
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        selectedTab = 1
                    },
                    modifier = Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(if (fxState.fxEnabled) WarmGoldSoft else NightSurfaceElevated)
                        .testTag("sheet_open_eq_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Tune,
                        contentDescription = stringResource(R.string.eq_title),
                        tint = if (fxState.fxEnabled) WarmGold else NightOnSurfaceMuted
                    )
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

            Spacer(modifier = Modifier.height(22.dp))

            // Adaptive Bitrate & Stall Guard Mode Card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = NightCanvas,
                border = BorderStroke(0.75.dp, NightOutline)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Outlined.Speed,
                                contentDescription = null,
                                tint = WarmGold,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.abr_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = NightOnCanvas
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AdaptiveBitrateMode.entries.forEach { mode ->
                            val isSelected = playbackState.adaptiveMode == mode
                            OutlinedButton(
                                onClick = {
                                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                    viewModel.setAdaptiveBitrateMode(mode)
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 40.dp)
                                    .testTag("abr_mode_${mode.name.lowercase()}"),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                                border = BorderStroke(
                                    0.75.dp,
                                    if (isSelected) WarmGoldBorder else NightOutline
                                ),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = if (isSelected) WarmGoldSoft else NightSurface,
                                    contentColor = if (isSelected) WarmGold else NightOnSurfaceMuted
                                )
                            ) {
                                Text(
                                    text = mode.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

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

@Composable
private fun SheetTabPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .height(40.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = if (selected) WarmGoldSoft else NightCanvas,
        border = if (selected) BorderStroke(0.75.dp, WarmGoldBorder) else null
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) WarmGold else NightOnSurfaceMuted,
                maxLines = 1
            )
        }
    }
}
