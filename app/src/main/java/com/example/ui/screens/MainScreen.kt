package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.*
import com.example.R
import com.example.audio.AudioFxManager
import com.example.audio.BatteryMonitor
import com.example.service.PlaybackPersistence
import com.example.service.PlaybackStateHolder
import com.example.ui.RadioViewModel
import com.example.ui.theme.*
import kotlinx.coroutines.launch

sealed class Screen(
    val route: String,
    val title: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    object Home : Screen("home", "Tuner", Icons.Filled.Radio, Icons.Outlined.Radio)
    object Favorites : Screen("favorites", "Saved", Icons.Filled.Favorite, Icons.Outlined.FavoriteBorder)
    object Recent : Screen("recent", "History", Icons.Filled.History, Icons.Outlined.History)
    object Sync : Screen("sync", "Sync", Icons.Filled.CloudSync, Icons.Outlined.CloudSync)
    object Status : Screen("status", "System", Icons.Filled.Memory, Icons.Outlined.Memory)
}

@Composable
fun MainScreen(viewModel: RadioViewModel) {
    val navController = rememberNavController()
    val playbackState by PlaybackStateHolder.playbackState.collectAsStateWithLifecycle()
    val fxState by AudioFxManager.state.collectAsStateWithLifecycle()
    val systemStatus by BatteryMonitor.status.collectAsStateWithLifecycle()
    var showPlayerSheet by remember { mutableStateOf(false) }
    var playerSheetTab by remember { mutableStateOf(0) }
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val view = LocalView.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var bannerDismissed by remember {
        mutableStateOf(PlaybackPersistence.isRestrictionBannerDismissed(context))
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ -> }

    // Refresh restriction status on resume so banner auto-hides after user grants exemptions
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                BatteryMonitor.updateMetrics(context, isAudioPlaying = playbackState.isPlaying)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Request notification permission once on Android 13+ when playback starts
    LaunchedEffect(playbackState.currentStation) {
        if (playbackState.currentStation != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        BatteryMonitor.updateMetrics(context, isAudioPlaying = playbackState.isPlaying)
    }

    val showMessage: (String) -> Unit = { msg ->
        coroutineScope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(msg, duration = SnackbarDuration.Short)
        }
    }

    val items = listOf(
        Screen.Home,
        Screen.Favorites,
        Screen.Recent,
        Screen.Sync,
        Screen.Status
    )

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route
    val showRestrictionBanner = !bannerDismissed &&
        playbackState.currentStation != null &&
        currentRoute != Screen.Status.route &&
        (!systemStatus.isBackgroundDataUnrestricted || !systemStatus.isBatteryOptimizationIgnored)

    Scaffold(
        containerColor = NightCanvas,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState) { data ->
                Snackbar(
                    snackbarData = data,
                    containerColor = NightSurfaceElevated,
                    contentColor = NightOnCanvas,
                    actionColor = WarmGold,
                    shape = RoundedCornerShape(12.dp)
                )
            }
        },
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(NightSurface)
            ) {
                // Optional dismissible banner guiding users when OS battery/data restrictions threaten screen-off playback
                AnimatedVisibility(visible = showRestrictionBanner) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, top = 8.dp)
                            .testTag("restriction_warning_banner"),
                        shape = RoundedCornerShape(12.dp),
                        color = WarmGoldSoft,
                        border = BorderStroke(0.75.dp, WarmGoldBorder)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Shield,
                                contentDescription = null,
                                tint = WarmGold,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.banner_restriction_warning),
                                style = MaterialTheme.typography.bodySmall,
                                color = NightOnCanvas,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = {
                                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                    navController.navigate(Screen.Status.route) {
                                        popUpTo(navController.graph.findStartDestination().id) {
                                            saveState = true
                                        }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                modifier = Modifier.testTag("banner_fix_button")
                            ) {
                                Text(
                                    text = stringResource(R.string.banner_fix_action),
                                    color = WarmGold,
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                            IconButton(
                                onClick = {
                                    bannerDismissed = true
                                    PlaybackPersistence.setRestrictionBannerDismissed(context, true)
                                },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("banner_dismiss_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Dismiss",
                                    tint = NightOnSurfaceMuted,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }

                // Floating Mini-Player Bar
                playbackState.currentStation?.let { station ->
                    val displayBitrate = when {
                        playbackState.activeBitrateKbps > 0 -> playbackState.activeBitrateKbps
                        station.bitrate > 0 -> station.bitrate
                        else -> 128
                    }
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .clickable {
                                view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                playerSheetTab = 0
                                showPlayerSheet = true
                            },
                        shape = RoundedCornerShape(16.dp),
                        color = NightSurfaceElevated,
                        border = BorderStroke(0.75.dp, WarmGoldBorder)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(WarmGoldSoft),
                                contentAlignment = Alignment.Center
                            ) {
                                if (playbackState.isBuffering) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = WarmGold
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Filled.GraphicEq,
                                        contentDescription = null,
                                        tint = WarmGold,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.width(12.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = station.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = NightOnCanvas,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = when {
                                        playbackState.errorMessage != null -> playbackState.errorMessage!!
                                        playbackState.isBuffering -> "Buffering stream…"
                                        playbackState.isFallbackActive -> "Low-BW · ${station.codec} ${displayBitrate}k"
                                        playbackState.isPlaying -> "Live · ${station.codec} ${displayBitrate}k"
                                        else -> "Paused · Tap to expand"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (playbackState.errorMessage != null) NightError else WarmGold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            // Quick Equalizer Shortcut
                            IconButton(
                                onClick = {
                                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                    playerSheetTab = 1
                                    showPlayerSheet = true
                                },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("mini_player_eq_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Tune,
                                    contentDescription = stringResource(R.string.eq_title),
                                    tint = if (fxState.fxEnabled) WarmGold else NightOnSurfaceMuted
                                )
                            }

                            IconButton(
                                onClick = {
                                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                    viewModel.togglePlayPause()
                                },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Icon(
                                    imageVector = if (playbackState.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                    contentDescription = if (playbackState.isPlaying) "Pause" else "Play",
                                    tint = WarmGold
                                )
                            }

                            IconButton(
                                onClick = {
                                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                    viewModel.stopPlayback()
                                    PlaybackStateHolder.clearSession()
                                },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Stop",
                                    tint = NightOnSurfaceMuted
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(color = NightOutline, thickness = 0.75.dp)

                NavigationBar(
                    containerColor = NightSurface,
                    contentColor = NightOnCanvas,
                    windowInsets = WindowInsets.navigationBars
                ) {
                    items.forEach { screen ->
                        val selected = currentRoute == screen.route
                        NavigationBarItem(
                            icon = {
                                Icon(
                                    imageVector = if (selected) screen.selectedIcon else screen.unselectedIcon,
                                    contentDescription = screen.title
                                )
                            },
                            label = {
                                Text(
                                    text = screen.title,
                                    style = MaterialTheme.typography.labelSmall
                                )
                            },
                            selected = selected,
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = WarmGold,
                                selectedTextColor = WarmGold,
                                indicatorColor = WarmGoldSoft,
                                unselectedIconColor = NightOnSurfaceMuted,
                                unselectedTextColor = NightOnSurfaceMuted
                            ),
                            onClick = {
                                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                if (currentRoute != screen.route) {
                                    navController.navigate(screen.route) {
                                        popUpTo(navController.graph.findStartDestination().id) {
                                            saveState = true
                                        }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = Screen.Home.route,
            modifier = Modifier.padding(innerPadding)
        ) {
            composable(Screen.Home.route) { HomeScreen(viewModel, showMessage) }
            composable(Screen.Favorites.route) { FavoritesScreen(viewModel, showMessage) }
            composable(Screen.Recent.route) { RecentScreen(viewModel, showMessage) }
            composable(Screen.Sync.route) { SyncScreen(viewModel) }
            composable(Screen.Status.route) {
                StatusScreen(onEngineModeSelected = viewModel::setStreamEngineMode)
            }
        }

        if (showPlayerSheet) {
            PlayerModalSheet(
                viewModel = viewModel,
                initialTab = playerSheetTab,
                onDismiss = { showPlayerSheet = false }
            )
        }
    }
}
