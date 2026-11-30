package com.example.service

import com.example.data.db.StationEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class PlaybackState(
    val currentStation: StationEntity? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val volume: Float = 1.0f,
    val errorMessage: String? = null
)

object PlaybackStateHolder {
    private val _playbackState = MutableStateFlow(PlaybackState())
    val playbackState: StateFlow<PlaybackState> = _playbackState.asStateFlow()

    fun updateStation(station: StationEntity?) {
        _playbackState.update { it.copy(currentStation = station, errorMessage = null) }
    }

    fun updateFavoriteStatus(uuid: String, isFavorite: Boolean) {
        _playbackState.update { state ->
            val current = state.currentStation
            if (current != null && current.stationuuid == uuid) {
                state.copy(currentStation = current.copy(isFavorite = isFavorite))
            } else {
                state
            }
        }
    }

    fun updatePlaying(isPlaying: Boolean) {
        _playbackState.update {
            it.copy(
                isPlaying = isPlaying,
                errorMessage = if (isPlaying) null else it.errorMessage
            )
        }
    }

    fun updateBuffering(isBuffering: Boolean) {
        _playbackState.update { it.copy(isBuffering = isBuffering) }
    }

    fun updateVolume(volume: Float) {
        _playbackState.update { it.copy(volume = volume.coerceIn(0f, 1f)) }
    }

    fun updateError(message: String?) {
        _playbackState.update {
            it.copy(errorMessage = message, isBuffering = false, isPlaying = false)
        }
    }

    fun clearSession() {
        _playbackState.value = PlaybackState()
    }
}
