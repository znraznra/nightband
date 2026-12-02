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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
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
import com.example.ui.components.EqualizerPanel
import com.example.ui.components.TunerDialVisualizer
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
        containerColor = NightCanvas,
        dragHandle = {
            BottomSheetDefaults.DragHandle(color = NightOutline)
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Top bar: TUNER | EQUALIZER segmented switcher + ON AIR pill
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = NightSurface,
                    border = BorderStroke(0.75.dp, NightOutline)
                ) {
                    Row(modifier = Modifier.padding(3.dp)) {
                        SheetTabPill(
                            label = stringResource(R.string.eq_tab_tuner).uppercase(),
                            selected = selectedTab == 0,
                            onClick = {
                                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                selectedTab = 0
                            },
                            modifier = Modifier.testTag("sheet_tab_tuner")
                        )
                        SheetTabPill(
                            label = if (fxState.fxEnabled) {
                                "${stringResource(R.string.eq_tab_fx).uppercase()} · ON"
                            } else {
                                stringResource(R.string.eq_tab_fx).uppercase()
                            },
                            selected = selectedTab == 1,
                            onClick = {
                                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                selectedTab = 1
                            },
                            modifier = Modifier.testTag("sheet_tab_equalizer")
                        )
                    }
                }

                val isLiveAccent = playbackState.errorMessage == null &&
                    (playbackState.isPlaying || playbackState.isBuffering)
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = when {
                        playbackState.errorMessage != null -> NightError.copy(alpha = 0.18f)
                        isLiveAccent -> WarmGold
                        else -> NightSurfaceElevated
                    }
                ) {
                    Text(
                        text = when {
                            playbackState.errorMessage != null -> "INTERRUPTED"
                            playbackState.isBuffering -> "LOADING…"
                            playbackState.isFallbackActive -> "● LOW-BW · LIVE"
                            playbackState.isPlaying -> "● ON AIR · LIVE"
                            else -> "PAUSED"
                        },
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = when {
                            playbackState.errorMessage != null -> NightError
                            isLiveAccent -> NightOnAccent
                            else -> NightOnSurfaceMuted
                        },
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            if (selectedTab == 1) {
                EqualizerPanel(modifier = Modifier.fillMaxWidth())
                Spacer(modifier = Modifier.height(20.dp))
                return@Column
            }

            // Main Tuner Player Card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(28.dp),
                color = NightSurface,
                border = BorderStroke(0.75.dp, NightOutline)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    TunerDialVisualizer(
                        isPlaying = playbackState.isPlaying,
                        modifier = Modifier.size(204.dp)
                    )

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
                        text = "${station?.country ?: "Global"} · ${station?.codec ?: "MP3"} · $displayBitrate kbps".uppercase(),
                        style = MaterialTheme.typography.labelMedium,
                        color = NightOnSurfaceMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    if (!playbackState.abrStatusNote.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(8.dp))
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

                    // Primary Playback Controls
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (station != null) {
                            Surface(
                                shape = CircleShape,
                                color = NightSurfaceElevated,
                                border = BorderStroke(0.75.dp, NightOutline),
                                modifier = Modifier.size(50.dp)
                            ) {
                                IconButton(
                                    onClick = {
                                        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                        viewModel.toggleFavorite(station)
                                    },
                                    modifier = Modifier.fillMaxSize()
                                ) {
                                    Icon(
                                        imageVector = if (station.isFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                                        contentDescription = "Toggle Favorite",
                                        tint = if (station.isFavorite) WarmGold else NightOnCanvas
                                    )
                                }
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
                                contentColor = NightOnAccent
                            )
                        ) {
                            if (playbackState.isBuffering) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(28.dp),
                                    color = NightOnAccent,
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

                        Surface(
                            shape = CircleShape,
                            color = if (fxState.fxEnabled) WarmGoldSoft else NightSurfaceElevated,
                            border = BorderStroke(0.75.dp, if (fxState.fxEnabled) WarmGoldBorder else NightOutline),
                            modifier = Modifier.size(50.dp)
                        ) {
                            IconButton(
                                onClick = {
                                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                    selectedTab = 1
                                },
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag("sheet_open_eq_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Tune,
                                    contentDescription = stringResource(R.string.eq_title),
                                    tint = if (fxState.fxEnabled) WarmGold else NightOnCanvas
                                )
                            }
                        }

                        if (station != null) {
                            Surface(
                                shape = CircleShape,
                                color = NightSurfaceElevated,
                                border = BorderStroke(0.75.dp, NightOutline),
                                modifier = Modifier.size(50.dp)
                            ) {
                                IconButton(
                                    onClick = {
                                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                        shareStationUrl(context, station.name, station.urlResolved.ifBlank { station.url })
                                    },
                                    modifier = Modifier.fillMaxSize()
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Share,
                                        contentDescription = "Share Station URL",
                                        tint = NightOnCanvas
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(20.dp))
                    HorizontalDivider(color = NightOutline, thickness = 0.75.dp)
                    Spacer(modifier = Modifier.height(14.dp))

                    // Stream Quality selector
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Speed,
                            contentDescription = null,
                            tint = WarmGold,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.abr_title),
                            style = MaterialTheme.typography.labelMedium,
                            color = NightOnSurfaceMuted
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AdaptiveBitrateMode.entries.forEach { mode ->
                            val isSelected = playbackState.adaptiveMode == mode
                            Surface(
                                shape = RoundedCornerShape(18.dp),
                                color = if (isSelected) WarmGoldSoft else NightSurfaceElevated,
                                border = BorderStroke(
                                    1.dp,
                                    if (isSelected) WarmGold else NightOutline
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 40.dp)
                                    .clip(RoundedCornerShape(18.dp))
                                    .clickable {
                                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                        viewModel.setAdaptiveBitrateMode(mode)
                                    }
                                    .testTag("abr_mode_${mode.name.lowercase()}")
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp)) {
                                    Text(
                                        text = mode.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (isSelected) NightOnCanvas else NightOnSurfaceMuted,
                                        maxLines = 1,
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // Sleep Timer compact panel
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
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Sleep Timer",
                                style = MaterialTheme.typography.labelMedium,
                                color = NightOnSurfaceMuted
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

                    Spacer(modifier = Modifier.height(10.dp))

                    if (isTimerActive) {
                        OutlinedButton(
                            onClick = {
                                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                SleepTimerManager.cancelTimer()
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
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
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = NightSurfaceElevated,
                                    border = BorderStroke(0.75.dp, NightOutline),
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minHeight = 38.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable {
                                            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                            SleepTimerManager.startTimer(context, mins)
                                        }
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 8.dp)) {
                                        Text(
                                            text = "${mins}m",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = NightOnCanvas
                                        )
                                    }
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
            .defaultMinSize(minHeight = 34.dp)
            .clip(RoundedCornerShape(17.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(17.dp),
        color = if (selected) NightSurfaceElevated else Color.Transparent
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = if (selected) NightOnCanvas else NightOnSurfaceMuted,
                maxLines = 1
            )
        }
    }
}
