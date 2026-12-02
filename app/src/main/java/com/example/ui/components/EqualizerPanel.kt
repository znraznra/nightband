package com.example.ui.components

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.SurroundSound
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.audio.AudioFxManager
import com.example.ui.theme.*
import kotlin.math.roundToInt

@Composable
fun EqualizerPanel(
    modifier: Modifier = Modifier
) {
    val fxState by AudioFxManager.state.collectAsStateWithLifecycle()
    val view = LocalView.current

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Master FX Toggle + Reset Header Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            color = NightSurface,
            border = BorderStroke(
                0.75.dp,
                if (fxState.fxEnabled) WarmGoldBorder else NightOutline
            )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(if (fxState.fxEnabled) WarmGoldSoft else NightSurfaceElevated),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Tune,
                            contentDescription = null,
                            tint = if (fxState.fxEnabled) WarmGold else NightOnSurfaceMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = stringResource(R.string.eq_master_toggle),
                            style = MaterialTheme.typography.titleSmall,
                            color = NightOnCanvas
                        )
                        Text(
                            text = if (fxState.fxEnabled) {
                                "Active · ${AudioFxManager.presets.getOrNull(fxState.selectedPresetIndex)?.name ?: "Custom"}"
                            } else {
                                "Bypassed · Pure audio offload"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (fxState.fxEnabled) WarmGold else NightOnSurfaceMuted
                        )
                    }
                }

                IconButton(
                    onClick = {
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        AudioFxManager.resetToFlat()
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("eq_reset_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.RestartAlt,
                        contentDescription = stringResource(R.string.eq_reset),
                        tint = NightOnSurfaceMuted
                    )
                }

                Switch(
                    checked = fxState.fxEnabled,
                    onCheckedChange = {
                        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        AudioFxManager.setFxEnabled(it)
                    },
                    modifier = Modifier.testTag("eq_master_switch"),
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = NightOnAccent,
                        checkedTrackColor = WarmGold,
                        uncheckedThumbColor = NightOnSurfaceMuted,
                        uncheckedTrackColor = NightSurfaceElevated
                    )
                )
            }
        }

        // Preset Chips
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            itemsIndexed(AudioFxManager.presets) { index, preset ->
                val selected = fxState.selectedPresetIndex == index && (fxState.fxEnabled || index == 0)
                FilterChip(
                    selected = selected,
                    onClick = {
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        AudioFxManager.selectPreset(index)
                    },
                    label = {
                        Text(
                            text = preset.name,
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium)
                        )
                    },
                    shape = RoundedCornerShape(18.dp),
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = NightSurface,
                        labelColor = NightOnCanvas,
                        selectedContainerColor = NightChipSelectedBg,
                        selectedLabelColor = NightChipSelectedFg
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = selected,
                        borderColor = NightOutline,
                        selectedBorderColor = NightChipSelectedBg
                    ),
                    modifier = Modifier.testTag("eq_preset_${preset.name.lowercase().replace(" ", "_")}")
                )
            }
        }

        // 5-Band Graphic Equalizer Console
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            color = NightSurface,
            border = BorderStroke(0.75.dp, NightOutline)
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "${fxState.bandCount}-BAND EQUALIZER",
                            style = MaterialTheme.typography.labelMedium,
                            color = WarmGold
                        )
                        Text(
                            text = "Acoustic Contour",
                            style = MaterialTheme.typography.titleMedium,
                            color = NightOnCanvas
                        )
                    }
                    Text(
                        text = "${fxState.minBandLevelMb / 100} dB to +${fxState.maxBandLevelMb / 100} dB",
                        style = MaterialTheme.typography.labelSmall,
                        color = NightOnSurfaceMuted
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    for (bandIdx in 0 until fxState.bandCount) {
                        val levelMb = fxState.bandLevelsMb.getOrElse(bandIdx) { 0 }
                        val freqHz = fxState.bandCenterHz.getOrElse(bandIdx) { 1000 }
                        VerticalEqBandSlider(
                            freqLabel = formatFreqLabel(freqHz),
                            levelMb = levelMb,
                            minMb = fxState.minBandLevelMb,
                            maxMb = fxState.maxBandLevelMb,
                            enabled = fxState.fxEnabled,
                            onLevelChanged = { nextMb ->
                                AudioFxManager.setBandLevel(bandIdx, nextMb)
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("eq_band_$bandIdx")
                        )
                    }
                }
            }
        }

        // Bass Boost, Virtualizer, Loudness Boost & Output Volume Sliders
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            color = NightSurface,
            border = BorderStroke(0.75.dp, NightOutline)
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "DYNAMICS & OUTPUT",
                    style = MaterialTheme.typography.labelMedium,
                    color = WarmGold
                )

                EffectSliderRow(
                    icon = Icons.Outlined.GraphicEq,
                    label = stringResource(R.string.eq_bass_boost),
                    valueText = "${(fxState.bassStrength / 10f).roundToInt()}%",
                    value = fxState.bassStrength / 1000f,
                    onValueChange = { AudioFxManager.setBassStrength((it * 1000f).roundToInt()) },
                    testTag = "eq_bass_slider"
                )

                EffectSliderRow(
                    icon = Icons.Outlined.SurroundSound,
                    label = stringResource(R.string.eq_virtualizer),
                    valueText = "${(fxState.virtualizerStrength / 10f).roundToInt()}%",
                    value = fxState.virtualizerStrength / 1000f,
                    onValueChange = { AudioFxManager.setVirtualizerStrength((it * 1000f).roundToInt()) },
                    testTag = "eq_virtualizer_slider"
                )

                EffectSliderRow(
                    icon = Icons.Outlined.Tune,
                    label = stringResource(R.string.eq_loudness),
                    valueText = "+${String.format("%.1f", fxState.loudnessGainMb / 100f)} dB",
                    value = fxState.loudnessGainMb / 1000f,
                    onValueChange = { AudioFxManager.setLoudnessGain((it * 1000f).roundToInt()) },
                    testTag = "eq_loudness_slider"
                )

                HorizontalDivider(color = NightOutline, thickness = 0.75.dp)

                EffectSliderRow(
                    icon = Icons.AutoMirrored.Outlined.VolumeUp,
                    label = stringResource(R.string.eq_volume),
                    valueText = "${(fxState.userVolume * 100f).roundToInt()}%",
                    value = fxState.userVolume,
                    onValueChange = { AudioFxManager.setUserVolume(it) },
                    testTag = "eq_volume_slider"
                )
            }
        }
    }
}

@Composable
private fun VerticalEqBandSlider(
    freqLabel: String,
    levelMb: Int,
    minMb: Int,
    maxMb: Int,
    enabled: Boolean,
    onLevelChanged: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val span = (maxMb - minMb).coerceAtLeast(1)
    val fraction = ((levelMb - minMb).toFloat() / span.toFloat()).coerceIn(0f, 1f)
    val zeroFraction = ((0 - minMb).toFloat() / span.toFloat()).coerceIn(0f, 1f)
    val dbValue = levelMb / 100f
    var trackHeightPx by remember { mutableStateOf(1) }

    val currentOnChanged by rememberUpdatedState(onLevelChanged)

    Column(
        modifier = modifier.widthIn(min = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = if (dbValue >= 0f) "+${dbValue.roundToInt()}" else "${dbValue.roundToInt()}",
            style = MaterialTheme.typography.labelSmall,
            color = if (enabled && levelMb != 0) WarmGold else NightOnSurfaceMuted,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(6.dp))

        Box(
            modifier = Modifier
                .width(48.dp)
                .height(126.dp)
                .onSizeChanged { trackHeightPx = it.height.coerceAtLeast(1) }
                .pointerInput(minMb, maxMb) {
                    detectTapGestures { offset ->
                        val norm = (1f - (offset.y / trackHeightPx.toFloat())).coerceIn(0f, 1f)
                        currentOnChanged((minMb + norm * span).roundToInt())
                    }
                }
                .pointerInput(minMb, maxMb) {
                    detectVerticalDragGestures { change, _ ->
                        change.consume()
                        val norm = (1f - (change.position.y / trackHeightPx.toFloat())).coerceIn(0f, 1f)
                        currentOnChanged((minMb + norm * span).roundToInt())
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .width(6.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(3.dp))
                    .background(NightSurfaceElevated)
            )

            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = (126f * zeroFraction).dp)
                    .width(16.dp)
                    .height(1.dp)
                    .background(NightOutline)
            )

            val barColor = if (enabled) WarmGold else NightOnSurfaceMuted.copy(alpha = 0.55f)
            val fillBottomFraction = minOf(fraction, zeroFraction)
            val fillTopFraction = maxOf(fraction, zeroFraction)
            val fillHeightDp = ((fillTopFraction - fillBottomFraction) * 126f).dp.coerceAtLeast(2.dp)
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = (fillBottomFraction * 126f).dp)
                    .width(6.dp)
                    .height(fillHeightDp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(barColor)
            )

            val thumbOffsetDp = (fraction * 110f).dp
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = thumbOffsetDp)
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(if (enabled) WarmGold else NightOnSurfaceMuted)
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = freqLabel,
            style = MaterialTheme.typography.labelSmall,
            color = NightOnSurfaceMuted,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun EffectSliderRow(
    icon: ImageVector,
    label: String,
    valueText: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    testTag: String
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = WarmGold,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodySmall,
                    color = NightOnCanvas
                )
            }
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelSmall,
                color = WarmGold
            )
        }
        Slider(
            value = value.coerceIn(0f, 1f),
            onValueChange = onValueChange,
            modifier = Modifier
                .fillMaxWidth()
                .testTag(testTag),
            colors = SliderDefaults.colors(
                thumbColor = WarmGold,
                activeTrackColor = WarmGold,
                inactiveTrackColor = NightSurfaceElevated
            )
        )
    }
}

private fun formatFreqLabel(hz: Int): String {
    return if (hz >= 1000) {
        val khz = hz / 1000f
        if (khz % 1f < 0.05f) "${khz.roundToInt()}k" else String.format("%.1fk", khz)
    } else {
        "${hz}Hz"
    }
}
