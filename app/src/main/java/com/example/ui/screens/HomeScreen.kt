package com.example.ui.screens

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Search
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

private val quickGenres = listOf(
    "Ambient",
    "Jazz",
    "Lo-Fi",
    "Classical",
    "Chillout",
    "Electronic",
    "News"
)

@Composable
fun HomeScreen(
    viewModel: RadioViewModel,
    onShowMessage: (String) -> Unit,
    onOpenSettings: () -> Unit = {}
) {
    val query by viewModel.searchQuery.collectAsStateWithLifecycle()
    val selectedGenre by viewModel.selectedGenre.collectAsStateWithLifecycle()
    val allStations by viewModel.allStations.collectAsStateWithLifecycle()
    val searchResults by viewModel.searchResults.collectAsStateWithLifecycle()
    val totalCount by viewModel.totalStationCount.collectAsStateWithLifecycle()
    val displayLimit by viewModel.displayLimit.collectAsStateWithLifecycle()
    val isSyncing by viewModel.isSyncing.collectAsStateWithLifecycle()
    val isSearchingRemote by viewModel.isSearchingRemote.collectAsStateWithLifecycle()
    val playbackState by PlaybackStateHolder.playbackState.collectAsStateWithLifecycle()
    val view = LocalView.current
    var showAddCustomDialog by remember { mutableStateOf(false) }

    val isFiltering = query.isNotBlank() || !selectedGenre.isNullOrBlank()
    val displayedStations = if (isFiltering) searchResults else allStations

    LaunchedEffect(displayedStations, isFiltering) {
        if (isFiltering && displayedStations.isNotEmpty()) {
            withFrameNanos { }
            viewModel.onSearchResultsRendered()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .padding(horizontal = 16.dp)
    ) {
        Spacer(modifier = Modifier.height(10.dp))

        // Header: Dot-matrix icon beside stacked NIGHTBAND / Live Tuner, right-side actions on same row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                DotMatrixEmblem(
                    modifier = Modifier.size(44.dp),
                    accentDotColor = if (playbackState.isPlaying) WarmGold else NightDotOuter
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "NIGHTBAND",
                        style = MaterialTheme.typography.labelMedium,
                        color = WarmGold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Live Tuner",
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
                    border = BorderStroke(0.75.dp, NightOutline)
                ) {
                    Text(
                        text = "$totalCount",
                        style = MaterialTheme.typography.labelSmall,
                        color = NightOnSurfaceMuted,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                    )
                }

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
                        .testTag("add_custom_station_button")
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
                        .testTag("header_settings_button")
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

        Spacer(modifier = Modifier.height(14.dp))

        // Modern pill search field
        OutlinedTextField(
            value = query,
            onValueChange = { viewModel.setSearchQuery(it) },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("search_input"),
            placeholder = {
                Text(
                    text = stringResource(R.string.search_placeholder),
                    style = MaterialTheme.typography.bodyMedium,
                    color = NightOnSurfaceMuted
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = "Search",
                    tint = NightOnSurfaceMuted
                )
            },
            trailingIcon = {
                if (isSearchingRemote) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = WarmGold
                    )
                } else if (query.isNotEmpty()) {
                    IconButton(onClick = { viewModel.setSearchQuery("") }) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Clear search",
                            tint = NightOnSurfaceMuted
                        )
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(24.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = NightSurface,
                unfocusedContainerColor = NightSurface,
                focusedBorderColor = WarmGold,
                unfocusedBorderColor = NightOutline,
                focusedTextColor = NightOnCanvas,
                unfocusedTextColor = NightOnCanvas,
                cursorColor = WarmGold
            )
        )

        Spacer(modifier = Modifier.height(10.dp))

        // Quick Genre Filter Chips
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            items(quickGenres) { genre ->
                val selected = selectedGenre == genre
                FilterChip(
                    selected = selected,
                    onClick = {
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        viewModel.selectGenre(genre)
                    },
                    label = {
                        Text(
                            text = genre,
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium)
                        )
                    },
                    shape = RoundedCornerShape(20.dp),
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
                    )
                )
            }
        }

        if (isFiltering && displayedStations.isNotEmpty()) {
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${displayedStations.size} matches · Hold item for options",
                    style = MaterialTheme.typography.labelSmall,
                    color = NightOnSurfaceMuted
                )
                if (!selectedGenre.isNullOrBlank()) {
                    Text(
                        text = "Clear",
                        style = MaterialTheme.typography.labelSmall,
                        color = WarmGold,
                        modifier = Modifier
                            .clickable { viewModel.selectGenre(null) }
                            .padding(4.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Content Area
        if (displayedStations.isEmpty()) {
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
                    if (isSyncing || (isFiltering && isSearchingRemote)) {
                        CircularProgressIndicator(color = WarmGold)
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = if (isSyncing) "Loading starter stations…" else "Searching Radio Browser…",
                            style = MaterialTheme.typography.bodyLarge,
                            color = NightOnSurfaceMuted
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(64.dp)
                                .clip(CircleShape)
                                .background(NightSurface),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Radio,
                                contentDescription = null,
                                tint = WarmGold,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = if (totalCount == 0) {
                                "No stations cached yet"
                            } else {
                                "No stations found for '${query.ifBlank { selectedGenre ?: "" }}'"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            color = NightOnCanvas
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = if (totalCount == 0) {
                                "Sync a lightweight 500-station pack to start listening."
                            } else {
                                "Try a different station name, genre tag, or country."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = NightOnSurfaceMuted
                        )
                        if (totalCount == 0) {
                            Spacer(modifier = Modifier.height(20.dp))
                            Button(
                                onClick = {
                                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                    viewModel.syncStations(500)
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = WarmGold,
                                    contentColor = NightOnAccent
                                )
                            ) {
                                Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Load Starter Pack")
                            }
                        }
                    }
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
                items(displayedStations, key = { it.stationuuid }) { station ->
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

                // Paginated Load More footer for 128MB RAM ceiling
                if (!isFiltering && allStations.size >= displayLimit && totalCount > allStations.size) {
                    item(key = "load_more_footer") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            OutlinedButton(
                                onClick = {
                                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                    viewModel.loadMoreStations()
                                },
                                border = BorderStroke(1.dp, NightOutline),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = WarmGold)
                            ) {
                                Text("Load more (${allStations.size} of $totalCount)")
                            }
                        }
                    }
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
