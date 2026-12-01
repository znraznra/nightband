package com.example.ui.components

import android.content.Context
import android.content.Intent
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.db.StationEntity
import com.example.ui.theme.*

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun StationCard(
    station: StationEntity,
    isCurrentlyPlaying: Boolean = false,
    isCurrentStation: Boolean = false,
    onPlay: () -> Unit,
    onFavorite: () -> Unit,
    onShareFeedback: (String) -> Unit = {},
    onDeleteCustom: (() -> Unit)? = null
) {
    val isCustom = remember(station.stationuuid) { station.stationuuid.startsWith("custom-") }
    var menuExpanded by remember { mutableStateOf(false) }
    val view = LocalView.current
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current

    val initials = remember(station.name) {
        val parts = station.name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        when {
            parts.size >= 2 -> "${parts[0].first()}${parts[1].first()}".uppercase()
            parts.size == 1 && parts[0].length >= 2 -> parts[0].take(2).uppercase()
            parts.size == 1 -> parts[0].take(1).uppercase()
            else -> "FM"
        }
    }

    val shareUrl = remember(station.urlResolved, station.url) {
        station.urlResolved.ifBlank { station.url }
    }

    Box(modifier = Modifier.fillMaxWidth()) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .combinedClickable(
                    onClick = {
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        onPlay()
                    },
                    onLongClick = {
                        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        menuExpanded = true
                    }
                )
                .testTag("station_card_${station.stationuuid}"),
            shape = RoundedCornerShape(16.dp),
            color = if (isCurrentStation) NightSurfaceElevated else NightSurface,
            border = BorderStroke(
                width = if (isCurrentStation) 1.dp else 0.75.dp,
                color = if (isCurrentStation) WarmGoldBorder else NightOutline
            )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Lightweight geometric monogram badge (no bitmaps to protect 128MB RAM)
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isCurrentStation) WarmGoldSoft else NightSurfaceSubtle),
                    contentAlignment = Alignment.Center
                ) {
                    if (isCurrentlyPlaying) {
                        Icon(
                            imageVector = Icons.Filled.GraphicEq,
                            contentDescription = "Now playing",
                            tint = WarmGold,
                            modifier = Modifier.size(24.dp)
                        )
                    } else {
                        Text(
                            text = initials,
                            style = MaterialTheme.typography.titleSmall,
                            color = if (isCurrentStation) WarmGold else NightOnSurface,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = station.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (isCurrentStation) WarmGold else NightOnCanvas,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = if (isCustom) WarmGoldSoft else NightSurfaceSubtle
                        ) {
                            Text(
                                text = if (isCustom) {
                                    "CUSTOM · ${station.codec}"
                                } else {
                                    "${station.codec} · ${if (station.bitrate > 0) "${station.bitrate}k" else "AUTO"}"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isCurrentStation || isCustom) WarmGold else NightOnSurfaceMuted,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }

                        Text(
                            text = station.country,
                            style = MaterialTheme.typography.bodySmall,
                            color = NightOnSurfaceMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }

                    if (station.tags.isNotBlank()) {
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = station.tags.replace(",", " · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = NightOnSurfaceMuted.copy(alpha = 0.78f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.width(4.dp))

                IconButton(
                    onClick = {
                        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        onFavorite()
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("favorite_btn_${station.stationuuid}")
                ) {
                    Icon(
                        imageVector = if (station.isFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                        contentDescription = if (station.isFavorite) {
                            stringResource(R.string.action_remove_favorite)
                        } else {
                            stringResource(R.string.action_add_favorite)
                        },
                        tint = if (station.isFavorite) WarmGold else NightOnSurfaceMuted
                    )
                }

                FilledTonalIconButton(
                    onClick = {
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        onPlay()
                    },
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = if (isCurrentStation) WarmGold else NightSurfaceElevated,
                        contentColor = if (isCurrentStation) NightCanvas else WarmGold
                    ),
                    modifier = Modifier
                        .size(40.dp)
                        .testTag("play_btn_${station.stationuuid}")
                ) {
                    Icon(
                        imageVector = if (isCurrentlyPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = if (isCurrentlyPlaying) "Pause" else "Play",
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        // Long-press Context Menu for quick Favorite & Share actions
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
            modifier = Modifier
                .background(NightSurfaceElevated)
                .testTag("station_context_menu")
        ) {
            DropdownMenuItem(
                text = {
                    Text(
                        text = if (station.isFavorite) {
                            stringResource(R.string.action_remove_favorite)
                        } else {
                            stringResource(R.string.action_add_favorite)
                        },
                        color = NightOnCanvas
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = if (station.isFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                        contentDescription = null,
                        tint = WarmGold
                    )
                },
                onClick = {
                    menuExpanded = false
                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    onFavorite()
                    onShareFeedback(
                        if (station.isFavorite) "Removed ${station.name} from favorites"
                        else "Added ${station.name} to favorites"
                    )
                },
                modifier = Modifier.testTag("context_menu_favorite")
            )

            DropdownMenuItem(
                text = {
                    Text(
                        text = stringResource(R.string.action_share_station),
                        color = NightOnCanvas
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.Share,
                        contentDescription = null,
                        tint = WarmGold
                    )
                },
                onClick = {
                    menuExpanded = false
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    shareStationUrl(context, station.name, shareUrl)
                },
                modifier = Modifier.testTag("context_menu_share")
            )

            DropdownMenuItem(
                text = {
                    Text(
                        text = stringResource(R.string.action_copy_url),
                        color = NightOnCanvas
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = null,
                        tint = NightOnSurfaceMuted
                    )
                },
                onClick = {
                    menuExpanded = false
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    clipboardManager.setText(AnnotatedString(shareUrl))
                    onShareFeedback("Copied stream URL for ${station.name}")
                },
                modifier = Modifier.testTag("context_menu_copy")
            )

            HorizontalDivider(color = NightOutline)

            DropdownMenuItem(
                text = {
                    Text(
                        text = stringResource(R.string.action_play_now),
                        color = WarmGold,
                        fontWeight = FontWeight.SemiBold
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = null,
                        tint = WarmGold
                    )
                },
                onClick = {
                    menuExpanded = false
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    onPlay()
                },
                modifier = Modifier.testTag("context_menu_play")
            )

            if (isCustom && onDeleteCustom != null) {
                DropdownMenuItem(
                    text = {
                        Text(
                            text = stringResource(R.string.action_delete_custom_station),
                            color = NightError
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = null,
                            tint = NightError
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        onDeleteCustom()
                        onShareFeedback("Deleted ${station.name}")
                    },
                    modifier = Modifier.testTag("context_menu_delete_custom")
                )
            }
        }
    }
}

fun shareStationUrl(context: Context, stationName: String, url: String) {
    val shareIntent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, stationName)
        putExtra(Intent.EXTRA_TEXT, "Listen to $stationName on Nightband:\n$url")
    }
    val chooser = Intent.createChooser(shareIntent, context.getString(R.string.share_chooser_title))
    chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(chooser)
}
