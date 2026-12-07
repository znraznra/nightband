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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import com.example.ui.components.DotMatrixEmblem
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
    object Status : Screen("status", "Settings", Icons.Filled.Settings, Icons.Outlined.Settings)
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

    val navigateToTab: (Screen) -> Unit = { screen ->
        navController.navigate(screen.route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    val items = listOf(
        Screen.Home,
        Screen.Favorites,
        Screen.Recent,
        Screen.Status
    )

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route
    val showRestrictionBanner = !bannerDismissed &&
        playbackState.currentStation != null &&
        currentRoute != Screen.Status.route &&
        (!systemStatus.isBackgroundDataUnrestricted || !systemStatus.isBatteryOptimizationIgnored)

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(NightCanvas, NightCanvasBottom))),
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState) { data ->
                Snackbar(
                    snackbarData = data,
                    containerColor = NightSurfaceElevated,
                    contentColor = NightOnCanvas,
                    actionColor = WarmGold,
                    shape = RoundedCornerShape(14.dp)
                )
            }
        },
        bottomBar = {
            Column(
                modifier = Modifier.fillMaxWidth()
            ) {
                // Optional dismissible banner guiding users when OS battery/data restrictions threaten screen-off playback
                AnimatedVisibility(visible = showRestrictionBanner) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 14.dp, top = 6.dp)
                            .testTag("restriction_warning_banner"),
                        shape = RoundedCornerShape(14.dp),
                        color = NightSurface,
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
                                text = if (!systemStatus.isBatteryOptimizationIgnored) {
                                    stringResource(R.string.banner_whitelist_warning)
                                } else {
                                    stringResource(R.string.banner_restriction_warning)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = NightOnCanvas,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = {
                                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                    if (!systemStatus.isBatteryOptimizationIgnored) {
                                        BatteryMonitor.openBatteryWhitelistOrAppDetails(context)
                                    } else {
                                        BatteryMonitor.openUnrestrictedDataSettings(context)
                                    }
                                },
                                modifier = Modifier.testTag("banner_fix_button")
                            ) {
                                Text(
                                    text = if (!systemStatus.isBatteryOptimizationIgnored) {
                                        stringResource(R.string.banner_whitelist_action)
                                    } else {
                                        stringResource(R.string.banner_fix_action)
                                    },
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

                // Floating Mini-Player Pill
                playbackState.currentStation?.let { station ->
                    val displayBitrate = when {
                        playbackState.activeBitrateKbps > 0 -> playbackState.activeBitrateKbps
                        station.bitrate > 0 -> station.bitrate
                        else -> 128
                    }
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                            .clip(RoundedCornerShape(28.dp))
                            .clickable {
                                view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                playerSheetTab = 0
                                showPlayerSheet = true
                            }
                            .testTag("mini_player_bar"),
                        shape = RoundedCornerShape(28.dp),
                        color = NightMiniPlayerBg,
                        border = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.08f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.08f)),
                                contentAlignment = Alignment.Center
                            ) {
                                if (playbackState.isBuffering) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = WarmGold
                                    )
                                } else {
                                    DotMatrixEmblem(
                                        modifier = Modifier.size(28.dp),
                                        innerDotColor = NightMiniPlayerFg,
                                        outerDotColor = Color(0xFF8E8E93),
                                        accentDotColor = WarmGold
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.width(10.dp))

                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(
                                        when {
                                            playbackState.errorMessage != null -> NightError
                                            playbackState.isPlaying || playbackState.isBuffering -> WarmGold
                                            else -> NightOnSurfaceMuted
                                        }
                                    )
                            )

                            Spacer(modifier = Modifier.width(8.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = station.name,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = NightMiniPlayerFg,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = when {
                                        playbackState.errorMessage != null -> playbackState.errorMessage!!
                                        playbackState.isBuffering -> "LOADING…"
                                        playbackState.isFallbackActive -> "LOW-BW · ${station.codec} ${displayBitrate}k"
                                        playbackState.isPlaying -> "LIVE · ${station.codec} ${displayBitrate}k"
                                        else -> "PAUSED · TAP TO EXPAND"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (playbackState.errorMessage != null) NightError else Color(0xFFB0B0B8),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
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
                                    tint = NightMiniPlayerFg
                                )
                            }

                            // Circular EQ Chip Shortcut
                            Surface(
                                shape = CircleShape,
                                color = if (fxState.fxEnabled) WarmGold else Color.White.copy(alpha = 0.12f),
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .clickable {
                                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                        playerSheetTab = 1
                                        showPlayerSheet = true
                                    }
                                    .testTag("mini_player_eq_button")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = "EQ",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold
                                        ),
                                        color = if (fxState.fxEnabled) NightOnAccent else NightMiniPlayerFg
                                    )
                                }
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
                                    tint = Color(0xFF9E9EA7),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(color = NightOutline, thickness = 0.75.dp)

                NavigationBar(
                    containerColor = NightSurface.copy(alpha = 0.96f),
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
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                                    )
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
                                    navigateToTab(screen)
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
            composable(Screen.Home.route) {
                HomeScreen(
                    viewModel = viewModel,
                    onShowMessage = showMessage,
                    onOpenSettings = { navigateToTab(Screen.Status) }
                )
            }
            composable(Screen.Favorites.route) {
                FavoritesScreen(
                    viewModel = viewModel,
                    onShowMessage = showMessage,
                    onOpenSettings = { navigateToTab(Screen.Status) }
                )
            }
            composable(Screen.Recent.route) {
                RecentScreen(
                    viewModel = viewModel,
                    onShowMessage = showMessage,
                    onOpenSettings = { navigateToTab(Screen.Status) }
                )
            }
            composable(Screen.Status.route) {
                StatusScreen(
                    viewModel = viewModel,
                    onShowMessage = showMessage
                )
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
