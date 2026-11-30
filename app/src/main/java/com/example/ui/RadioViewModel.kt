package com.example.ui

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.NightbandApp
import com.example.data.db.StationEntity
import com.example.service.PlaybackStateHolder
import com.example.service.RadioPlayerService
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class RadioViewModel(application: Application) : AndroidViewModel(application), ComponentCallbacks2 {

    private val repository = (application as NightbandApp).repository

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

    val totalStationCount: StateFlow<Int> = repository.stationCount
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val allStations: StateFlow<List<StationEntity>> = _displayLimit
        .flatMapLatest { limit -> repository.getStationsPaged(limit) }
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

    val searchResults: StateFlow<List<StationEntity>> = effectiveFilter
        .debounce(300L)
        .distinctUntilChanged()
        .flatMapLatest { filter ->
            if (filter.isBlank()) {
                flowOf(emptyList())
            } else {
                // Trigger remote search in background if query >= 2 chars so online discovery works immediately
                if (filter.length >= 2) {
                    viewModelScope.launch {
                        _isSearchingRemote.value = true
                        repository.searchRemoteStations(filter)
                        _isSearchingRemote.value = false
                    }
                }
                repository.searchLocalStations(filter, limit = 80)
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init {
        application.registerComponentCallbacks(this)
        // Bootstrap a lightweight 500-station starter batch on first launch if DB is empty
        viewModelScope.launch {
            val count = repository.stationCount.first()
            if (count == 0) {
                syncStations(500)
            }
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
            repository.trimCaches()
            System.gc()
            _syncState.value = "Cleared cached non-favorite stations."
        }
    }

    fun toggleFavorite(station: StationEntity) {
        viewModelScope.launch {
            val nextFav = !station.isFavorite
            repository.setFavorite(station, nextFav)
            PlaybackStateHolder.updateFavoriteStatus(station.stationuuid, nextFav)
        }
    }

    fun playStation(station: StationEntity) {
        viewModelScope.launch {
            repository.markRecent(station)
            PlaybackStateHolder.updateStation(station.copy(isRecent = true))
            val primaryUrl = station.urlResolved.ifBlank { station.url }
            RadioPlayerService.playStream(
                context = getApplication(),
                url = primaryUrl,
                fallbackUrl = station.url,
                name = station.name,
                country = station.country
            )
        }
    }

    fun togglePlayPause() {
        val state = PlaybackStateHolder.playbackState.value
        val station = state.currentStation ?: return
        if (state.isPlaying || state.isBuffering) {
            RadioPlayerService.togglePauseResume(getApplication(), isCurrentlyPlaying = true)
        } else {
            playStation(station)
        }
    }

    fun stopPlayback() {
        RadioPlayerService.stopPlayback(getApplication())
    }

    override fun onTrimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        ) {
            _displayLimit.value = 40
            repository.trimCaches()
            System.gc()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    override fun onLowMemory() {
        _displayLimit.value = 40
        repository.trimCaches()
        System.gc()
    }

    override fun onCleared() {
        getApplication<Application>().unregisterComponentCallbacks(this)
        super.onCleared()
    }
}
