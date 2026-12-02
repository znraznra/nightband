package com.example.service

import com.example.data.db.StationEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class PlaybackState(
    val currentStation: StationEntity? = null,
    val originalHqStation: StationEntity? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val userVolume: Float = 1.0f,
    val sleepFadeFactor: Float = 1.0f,
    val volume: Float = 1.0f,
    val adaptiveMode: AdaptiveBitrateMode = AdaptiveBitrateMode.AUTO,
    val engineMode: StreamEngineMode = StreamEngineMode.EXOPLAYER_OKHTTP,
    val activeEngineLabel: String = "ExoPlayer + OkHttp",
    val bufferHealthText: String = "Standby",
    val activeBitrateKbps: Int = 0,
    val isFallbackActive: Boolean = false,
    val abrStatusNote: String? = null,
    val errorMessage: String? = null,
    val cpuWakeLockActive: Boolean = false,
    val wifiLockActive: Boolean = false,
    val screenOffEvents: List<String> = emptyList()
)

object PlaybackStateHolder {
    private val _playbackState = MutableStateFlow(PlaybackState())
    val playbackState: StateFlow<PlaybackState> = _playbackState.asStateFlow()

    fun updateGuardStatus(cpuWakeLockActive: Boolean, wifiLockActive: Boolean) {
        _playbackState.update {
            it.copy(
                cpuWakeLockActive = cpuWakeLockActive,
                wifiLockActive = wifiLockActive
            )
        }
    }

    fun recordDiagnostic(event: String) {
        val cal = java.util.Calendar.getInstance()
        val stamp = String.format(
            java.util.Locale.US,
            "%02d:%02d:%02d",
            cal.get(java.util.Calendar.HOUR_OF_DAY),
            cal.get(java.util.Calendar.MINUTE),
            cal.get(java.util.Calendar.SECOND)
        )
        val entry = "$stamp · $event"
        _playbackState.update { state ->
            val updated = (listOf(entry) + state.screenOffEvents).take(20)
            state.copy(screenOffEvents = updated)
        }
    }

    fun updateStation(station: StationEntity?, clearFallback: Boolean = true) {
        _playbackState.update {
            it.copy(
                currentStation = station,
                originalHqStation = if (clearFallback) null else it.originalHqStation,
                isFallbackActive = if (clearFallback) false else it.isFallbackActive,
                abrStatusNote = if (clearFallback) null else it.abrStatusNote,
                activeBitrateKbps = station?.bitrate ?: 0,
                errorMessage = null
            )
        }
    }

    fun activateLowBitrateFallback(originalHq: StationEntity, fallback: StationEntity, note: String) {
        _playbackState.update {
            it.copy(
                currentStation = fallback,
                originalHqStation = originalHq,
                isFallbackActive = true,
                activeBitrateKbps = fallback.bitrate,
                abrStatusNote = note,
                errorMessage = null
            )
        }
    }

    fun updateAdaptiveStatus(
        mode: AdaptiveBitrateMode = _playbackState.value.adaptiveMode,
        activeBitrateKbps: Int = _playbackState.value.activeBitrateKbps,
        note: String? = _playbackState.value.abrStatusNote
    ) {
        _playbackState.update {
            it.copy(
                adaptiveMode = mode,
                activeBitrateKbps = activeBitrateKbps,
                abrStatusNote = note
            )
        }
    }

    fun updateEngineMode(mode: StreamEngineMode) {
        _playbackState.update { it.copy(engineMode = mode) }
    }

    fun updateActiveEngine(label: String) {
        _playbackState.update { it.copy(activeEngineLabel = label) }
    }

    fun updateBufferHealth(status: String) {
        _playbackState.update { it.copy(bufferHealthText = status) }
    }

    fun updateFavoriteStatus(uuid: String, isFavorite: Boolean) {
        _playbackState.update { state ->
            val current = state.currentStation
            val hq = state.originalHqStation
            state.copy(
                currentStation = if (current != null && current.stationuuid == uuid) {
                    current.copy(isFavorite = isFavorite)
                } else {
                    current
                },
                originalHqStation = if (hq != null && hq.stationuuid == uuid) {
                    hq.copy(isFavorite = isFavorite)
                } else {
                    hq
                }
            )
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

    fun updateUserVolume(volume: Float) {
        val safeUser = volume.coerceIn(0f, 1f)
        _playbackState.update {
            it.copy(
                userVolume = safeUser,
                volume = (safeUser * it.sleepFadeFactor).coerceIn(0f, 1f)
            )
        }
    }

    fun updateSleepFade(fadeFactor: Float) {
        val safeFade = fadeFactor.coerceIn(0f, 1f)
        _playbackState.update {
            it.copy(
                sleepFadeFactor = safeFade,
                volume = (it.userVolume * safeFade).coerceIn(0f, 1f)
            )
        }
    }

    fun updateError(message: String?) {
        _playbackState.update {
            it.copy(errorMessage = message, isBuffering = false, isPlaying = false)
        }
    }

    fun clearSession() {
        val currentMode = _playbackState.value.adaptiveMode
        val currentEngineMode = _playbackState.value.engineMode
        val currentUserVol = _playbackState.value.userVolume
        val engineLabel = if (currentEngineMode == StreamEngineMode.EXOPLAYER_OKHTTP) {
            "ExoPlayer + OkHttp"
        } else {
            "AOSP Direct"
        }
        _playbackState.value = PlaybackState(
            adaptiveMode = currentMode,
            engineMode = currentEngineMode,
            activeEngineLabel = engineLabel,
            userVolume = currentUserVol,
            volume = currentUserVol
        )
    }
}
