package com.example.ui

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.os.Bundle
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewModelScope
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import com.example.NightbandApp
import com.example.data.db.StationEntity
import com.example.service.AdaptiveBitrateMode
import com.example.service.AppThemeMode
import com.example.service.PlaybackPersistence
import com.example.service.PlaybackStateHolder
import com.example.service.RadioPlayerService
import com.example.service.SharedPlayerManager
import com.example.service.StreamEngineMode
import com.example.widget.NightbandWidgetProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class RadioViewModel(application: Application) :
    AndroidViewModel(application),
    DefaultLifecycleObserver,
    ComponentCallbacks2 {

    private val repository = (application as NightbandApp).repository

    @Volatile
    private var mediaController: MediaController? = null

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _selectedGenre = MutableStateFlow<String?>(null)
    val selectedGenre: StateFlow<String?> = _selectedGenre.asStateFlow()

    private val _displayLimit = MutableStateFlow(60)
    val displayLimit: StateFlow<Int> = _displayLimit.asStateFlow()

    private val _syncState = MutableStateFlow<String?>(null)
    val syncState: StateFlow<String?> = _syncState.asStateFlow()

    private val _syncProgress = MutableStateFlow(0f)
    val syncProgress: StateFlow<Float> = _syncProgress.asStateFlow()

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    private val _isSearchingRemote = MutableStateFlow(false)
    val isSearchingRemote: StateFlow<Boolean> = _isSearchingRemote.asStateFlow()

    private val _searchResults = MutableStateFlow<List<StationEntity>>(emptyList())
    val searchResults: StateFlow<List<StationEntity>> = _searchResults.asStateFlow()

    private val _themeMode = MutableStateFlow(PlaybackPersistence.loadThemeMode(application))
    val themeMode: StateFlow<AppThemeMode> = _themeMode.asStateFlow()

    val totalStationCount: StateFlow<Int> = repository.stationCount
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val allStations: StateFlow<List<StationEntity>> = _displayLimit
        .flatMapLatest { limit ->
            if (limit <= 0) flowOf(emptyList()) else repository.getStationsPaged(limit)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val favoriteStations: StateFlow<List<StationEntity>> = repository.favoriteStations
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentStations: StateFlow<List<StationEntity>> = repository.recentStations
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val effectiveFilter: Flow<String> = combine(_searchQuery, _selectedGenre) { q, genre ->
        val trimmed = q.trim()
        when {
            trimmed.isNotEmpty() -> trimmed
            !genre.isNullOrBlank() -> genre
            else -> ""
        }
    }

    init {
        application.registerComponentCallbacks(this)

        // Debounced search flow (300ms + distinctUntilChanged) using one-shot Room cursor queries
        viewModelScope.launch {
            effectiveFilter
                .debounce(300L)
                .distinctUntilChanged()
                .collectLatest { filter ->
                    if (filter.isBlank()) {
                        _searchResults.value = emptyList()
                        repository.clearRoomQueryCache()
                    } else {
                        val localMatches = repository.searchLocalStationsOneShot(filter, limit = 80)
                        _searchResults.value = localMatches

                        if (filter.length >= 2) {
                            _isSearchingRemote.value = true
                            val remoteResult = repository.searchRemoteStations(filter)
                            _isSearchingRemote.value = false
                            if (remoteResult.isSuccess) {
                                _searchResults.value = repository.searchLocalStationsOneShot(filter, limit = 80)
                            }
                        }
                    }
                }
        }

        // Restore last active station into UI banner if service is already running/persisted
        val persisted = PlaybackPersistence.loadLastStation(application)
        if (persisted != null && PlaybackStateHolder.playbackState.value.currentStation == null) {
            PlaybackStateHolder.updateStation(persisted)
        }

        // Bootstrap starter pack on first launch if DB is empty
        viewModelScope.launch {
            val count = repository.stationCount.first()
            if (count == 0) {
                syncStations(500)
            }
        }
    }

    /**
     * Called immediately after Compose finishes rendering search results on screen
     * to release Room's SQLite query/page cache back to the OS.
     */
    fun onSearchResultsRendered() {
        viewModelScope.launch {
            repository.clearRoomQueryCache()
        }
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
        if (query.isNotBlank()) {
            _selectedGenre.value = null
        }
    }

    fun selectGenre(genre: String?) {
        _selectedGenre.value = if (_selectedGenre.value == genre) null else genre
        if (_selectedGenre.value != null) {
            _searchQuery.value = ""
        }
    }

    fun loadMoreStations() {
        _displayLimit.value = (_displayLimit.value + 60).coerceAtMost(600)
    }

    fun syncStations(cap: Int = 1500) {
        if (_isSyncing.value) return
        viewModelScope.launch {
            _isSyncing.value = true
            _syncProgress.value = 0f
            _syncState.value = "Connecting to Radio Browser (${repository.getCurrentMirrorName()})…"

            val result = repository.syncStations(cap) { synced, total, mirror ->
                val host = mirror.removePrefix("https://").removeSuffix("/")
                _syncProgress.value = (synced.toFloat() / total.coerceAtLeast(1)).coerceIn(0f, 1f)
                _syncState.value = "Synced $synced / $total stations via $host"
            }

            _isSyncing.value = false
            if (result.isSuccess) {
                val total = result.getOrDefault(0)
                _syncProgress.value = 1f
                _syncState.value = "Synced $total verified stations in 500-item batches."
            } else {
                _syncState.value = "Sync failed: ${result.exceptionOrNull()?.localizedMessage ?: "Network unavailable"}"
            }
        }
    }

    fun clearNonFavoriteCache() {
        viewModelScope.launch {
            repository.clearNonFavorites()
            _displayLimit.value = 60
            _syncState.value = "Cleared cached non-favorite stations."
        }
    }

    fun toggleFavorite(station: StationEntity) {
        viewModelScope.launch {
            val nextFav = !station.isFavorite
            repository.setFavorite(station, nextFav)
            PlaybackStateHolder.updateFavoriteStatus(station.stationuuid, nextFav)
            // Keep one-shot search results in sync without retaining an open SQLite cursor
            _searchResults.update { list ->
                list.map { item ->
                    if (item.stationuuid == station.stationuuid) item.copy(isFavorite = nextFav) else item
                }
            }
        }
    }

    fun addCustomStation(
        name: String,
        url: String,
        tags: String,
        addToFavorites: Boolean,
        playImmediately: Boolean,
        onResult: (Result<StationEntity>) -> Unit
    ) {
        viewModelScope.launch {
            val result = repository.addCustomStation(
                name = name,
                rawUrl = url,
                tags = tags,
                addToFavorites = addToFavorites
            )
            result.onSuccess { created ->
                if (playImmediately) {
                    playStation(created)
                }
            }
            onResult(result)
        }
    }

    fun deleteCustomStation(station: StationEntity) {
        if (!station.stationuuid.startsWith("custom-")) return
        viewModelScope.launch {
            if (PlaybackStateHolder.playbackState.value.currentStation?.stationuuid == station.stationuuid) {
                stopPlayback()
                PlaybackStateHolder.clearSession()
            }
            repository.deleteCustomStation(station.stationuuid)
            _searchResults.update { list ->
                list.filterNot { it.stationuuid == station.stationuuid }
            }
        }
    }

    fun attachMediaController(controller: MediaController) {
        mediaController = controller
    }

    fun detachMediaController() {
        mediaController = null
    }

    fun playStation(station: StationEntity) {
        viewModelScope.launch {
            val app = getApplication<Application>()
            PlaybackPersistence.saveStation(app, station)
            PlaybackPersistence.savePlayingIntent(app, true)
            repository.markRecent(station)
            PlaybackStateHolder.updateStation(station.copy(isRecent = true))
            val primaryUrl = station.urlResolved.ifBlank { station.url }
            val controller = mediaController?.takeIf { it.isConnected }
            if (controller != null) {
                val args = Bundle().apply {
                    putString(RadioPlayerService.EXTRA_STREAM_URL, primaryUrl)
                    putString(RadioPlayerService.EXTRA_FALLBACK_URL, station.url)
                    putString(RadioPlayerService.EXTRA_STATION_NAME, station.name)
                    putString(RadioPlayerService.EXTRA_STATION_COUNTRY, station.country)
                }
                controller.sendCustomCommand(
                    SessionCommand(RadioPlayerService.ACTION_PLAY, Bundle.EMPTY),
                    args
                )
            } else {
                RadioPlayerService.playStream(
                    context = app,
                    url = primaryUrl,
                    fallbackUrl = station.url,
                    name = station.name,
                    country = station.country
                )
            }
            NightbandWidgetProvider.updateAllWidgets(app)
        }
    }

    fun togglePlayPause() {
        val app = getApplication<Application>()
        val state = PlaybackStateHolder.playbackState.value
        val station = state.currentStation ?: PlaybackPersistence.loadLastStation(app) ?: return
        val controller = mediaController?.takeIf { it.isConnected }
        if (state.isPlaying || state.isBuffering) {
            if (controller != null) {
                PlaybackPersistence.savePlayingIntent(app, false)
                controller.pause()
            } else {
                RadioPlayerService.togglePauseResume(app, isCurrentlyPlaying = true)
            }
        } else if (controller != null && controller.mediaItemCount > 0) {
            PlaybackPersistence.savePlayingIntent(app, true)
            controller.play()
        } else {
            playStation(station)
        }
    }

    fun stopPlayback() {
        val app = getApplication<Application>()
        val controller = mediaController?.takeIf { it.isConnected }
        if (controller != null) {
            PlaybackPersistence.savePlayingIntent(app, false)
            controller.sendCustomCommand(
                SessionCommand(RadioPlayerService.ACTION_STOP, Bundle.EMPTY),
                Bundle.EMPTY
            )
        } else {
            RadioPlayerService.stopPlayback(app)
        }
    }

    fun setAdaptiveBitrateMode(mode: AdaptiveBitrateMode) {
        val app = getApplication<Application>()
        PlaybackPersistence.saveAdaptiveMode(app, mode)
        PlaybackStateHolder.updateAdaptiveStatus(
            mode = mode,
            note = when (mode) {
                AdaptiveBitrateMode.LOW_BANDWIDTH -> "Low-BW mode active (<= 32 kbps cap)"
                AdaptiveBitrateMode.HIGH_QUALITY -> "HQ mode active (bitrate cap off)"
                AdaptiveBitrateMode.AUTO -> null
            }
        )
        SharedPlayerManager.setAdaptiveConstraints(
            mode = mode,
            degradedConnection = mode == AdaptiveBitrateMode.LOW_BANDWIDTH
        )
    }

    fun setStreamEngineMode(mode: StreamEngineMode) {
        val app = getApplication<Application>()
        val controller = mediaController?.takeIf { it.isConnected }
        if (controller != null) {
            PlaybackPersistence.saveEngineMode(app, mode)
            PlaybackStateHolder.updateEngineMode(mode)
            controller.sendCustomCommand(
                SessionCommand(RadioPlayerService.ACTION_SWITCH_ENGINE, Bundle.EMPTY),
                Bundle.EMPTY
            )
        } else {
            RadioPlayerService.switchEngine(app, mode)
        }
    }

    fun setThemeMode(mode: AppThemeMode) {
        _themeMode.value = mode
        PlaybackPersistence.saveThemeMode(getApplication(), mode)
    }

    fun restoreHqStream() {
        val hq = PlaybackStateHolder.playbackState.value.originalHqStation ?: return
        playStation(hq)
    }

    override fun onStart(owner: LifecycleOwner) {
        if (_displayLimit.value <= 0) {
            _displayLimit.value = 60
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        // Strict lifecycle-aware cleanup: drop heavy UI lists & Room query cache when backgrounded
        // while RadioPlayerService continues audio playback uninterrupted.
        _displayLimit.value = 0
        viewModelScope.launch {
            repository.clearRoomQueryCache()
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        ) {
            _displayLimit.value = if (level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) 0 else 30
            repository.trimCaches()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onLowMemory() {
        _displayLimit.value = 20
        repository.trimCaches()
    }

    override fun onCleared() {
        mediaController = null
        getApplication<Application>().unregisterComponentCallbacks(this)
        super.onCleared()
    }
}
