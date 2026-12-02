package com.example.audio

import android.content.Context
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.Virtualizer
import android.util.Log
import com.example.service.PlaybackStateHolder
import com.example.service.SharedPlayerManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.roundToInt

data class AudioFxPreset(
    val name: String,
    // Normalized weights (-1f..+1f) across low -> high bands, scaled to device dB range
    val bandWeights: List<Float>,
    val bassStrength: Int = 0,
    val virtualizerStrength: Int = 0,
    val loudnessGainMb: Int = 0
)

data class AudioFxState(
    val fxEnabled: Boolean = false,
    val selectedPresetIndex: Int = 0,
    val bandCount: Int = 5,
    val bandCenterHz: List<Int> = listOf(60, 230, 910, 3600, 14000),
    val minBandLevelMb: Int = -1500,
    val maxBandLevelMb: Int = 1500,
    val bandLevelsMb: List<Int> = listOf(0, 0, 0, 0, 0),
    val bassStrength: Int = 0,
    val virtualizerStrength: Int = 0,
    val loudnessGainMb: Int = 0,
    val userVolume: Float = 1.0f,
    val attachedSessionId: Int = 0,
    val isHardwareSupported: Boolean = true
)

object AudioFxManager {
    private const val PREFS_NAME = "nightband_audio_fx_prefs"
    private const val KEY_FX_ENABLED = "fx_enabled"
    private const val KEY_PRESET_INDEX = "preset_index"
    private const val KEY_BAND_LEVELS = "band_levels"
    private const val KEY_BASS = "bass_strength"
    private const val KEY_VIRTUALIZER = "virtualizer_strength"
    private const val KEY_LOUDNESS = "loudness_mb"
    private const val KEY_VOLUME = "user_volume"

    val presets: List<AudioFxPreset> = listOf(
        AudioFxPreset("Flat", listOf(0f, 0f, 0f, 0f, 0f), 0, 0, 0),
        AudioFxPreset("Night", listOf(0.20f, 0.12f, -0.15f, -0.10f, -0.22f), 180, 120, 150),
        AudioFxPreset("Bass Boost", listOf(0.55f, 0.30f, -0.05f, 0.05f, 0.15f), 650, 150, 200),
        AudioFxPreset("Vocal", listOf(-0.20f, 0.05f, 0.45f, 0.40f, 0.10f), 0, 100, 250),
        AudioFxPreset("Warm Jazz", listOf(0.25f, 0.15f, -0.10f, 0.18f, 0.28f), 250, 260, 120),
        AudioFxPreset("Electronic", listOf(0.42f, 0.20f, -0.18f, 0.25f, 0.45f), 480, 350, 200),
        AudioFxPreset("Custom", listOf(0f, 0f, 0f, 0f, 0f), 0, 0, 0)
    )

    private val _state = MutableStateFlow(AudioFxState())
    val state: StateFlow<AudioFxState> = _state.asStateFlow()

    @Volatile
    private var appContext: Context? = null

    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var virtualizer: Virtualizer? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var currentSessionId: Int = 0

    fun init(context: Context) {
        appContext = context.applicationContext
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedBands = prefs.getString(KEY_BAND_LEVELS, null)
            ?.split(",")
            ?.mapNotNull { it.toIntOrNull() }
            ?.takeIf { it.isNotEmpty() }
            ?: listOf(0, 0, 0, 0, 0)
        val savedVol = prefs.getFloat(KEY_VOLUME, 1.0f).coerceIn(0f, 1f)
        _state.update {
            it.copy(
                fxEnabled = prefs.getBoolean(KEY_FX_ENABLED, false),
                selectedPresetIndex = prefs.getInt(KEY_PRESET_INDEX, 0).coerceIn(0, presets.lastIndex),
                bandCount = savedBands.size,
                bandLevelsMb = savedBands,
                bassStrength = prefs.getInt(KEY_BASS, 0).coerceIn(0, 1000),
                virtualizerStrength = prefs.getInt(KEY_VIRTUALIZER, 0).coerceIn(0, 1000),
                loudnessGainMb = prefs.getInt(KEY_LOUDNESS, 0).coerceIn(0, 1000),
                userVolume = savedVol
            )
        }
        PlaybackStateHolder.updateUserVolume(savedVol)
    }

    private var pendingSessionId: Int = 0

    @Synchronized
    fun attachToSession(context: Context, audioSessionId: Int) {
        if (appContext == null) {
            init(context)
        }
        if (audioSessionId <= 0) return
        pendingSessionId = audioSessionId

        // Strictly lazy DSP: do not instantiate hardware audio effects unless the user
        // actually turned Equalizer FX ON, keeping raw USAGE_MEDIA output untouched.
        if (!_state.value.fxEnabled) {
            if (currentSessionId != 0 || equalizer != null) {
                releaseDspOnly()
            }
            _state.update { it.copy(attachedSessionId = audioSessionId) }
            return
        }

        if (currentSessionId == audioSessionId && equalizer != null) {
            applyCurrentSettingsToDsp()
            return
        }

        releaseDspOnly()
        currentSessionId = audioSessionId

        var eqAttached = false
        try {
            val eq = Equalizer(0, audioSessionId)
            equalizer = eq
            eqAttached = true
            val bands = eq.numberOfBands.toInt().coerceIn(2, 12)
            val range = eq.bandLevelRange
            val minMb = range.getOrNull(0)?.toInt() ?: -1500
            val maxMb = range.getOrNull(1)?.toInt() ?: 1500
            val centers = (0 until bands).map { idx ->
                (eq.getCenterFreq(idx.toShort()) / 1000).coerceAtLeast(20)
            }
            val currentLevels = _state.value.bandLevelsMb
            val resizedLevels = List(bands) { i ->
                val mappedIdx = if (currentLevels.size == bands) {
                    i
                } else {
                    ((i.toFloat() / (bands - 1).coerceAtLeast(1)) * (currentLevels.size - 1)).roundToInt()
                }
                currentLevels.getOrElse(mappedIdx) { 0 }.coerceIn(minMb, maxMb)
            }
            _state.update {
                it.copy(
                    bandCount = bands,
                    bandCenterHz = centers,
                    minBandLevelMb = minMb,
                    maxBandLevelMb = maxMb,
                    bandLevelsMb = resizedLevels,
                    attachedSessionId = audioSessionId,
                    isHardwareSupported = true
                )
            }
        } catch (e: Exception) {
            Log.w("AudioFxManager", "Equalizer unavailable on audioSessionId=$audioSessionId", e)
        }

        try {
            bassBoost = BassBoost(0, audioSessionId)
        } catch (e: Exception) {
            Log.w("AudioFxManager", "BassBoost unavailable", e)
        }

        try {
            virtualizer = Virtualizer(0, audioSessionId)
        } catch (e: Exception) {
            Log.w("AudioFxManager", "Virtualizer unavailable", e)
        }

        try {
            loudnessEnhancer = LoudnessEnhancer(audioSessionId)
        } catch (e: Exception) {
            Log.w("AudioFxManager", "LoudnessEnhancer unavailable", e)
        }

        if (!eqAttached && bassBoost == null && virtualizer == null && loudnessEnhancer == null) {
            _state.update { it.copy(attachedSessionId = audioSessionId, isHardwareSupported = false) }
        }

        applyCurrentSettingsToDsp()
    }

    fun setFxEnabled(enabled: Boolean) {
        _state.update { it.copy(fxEnabled = enabled) }
        SharedPlayerManager.setAudioEffectsActive(enabled)
        ensureDspMatchesFxState()
        applyCurrentSettingsToDsp()
        persist()
    }

    private fun ensureDspMatchesFxState() {
        val ctx = appContext ?: return
        val sid = if (pendingSessionId > 0) pendingSessionId else _state.value.attachedSessionId
        if (_state.value.fxEnabled) {
            if (sid > 0 && equalizer == null) {
                attachToSession(ctx, sid)
            }
        } else {
            releaseDspOnly()
        }
    }

    fun selectPreset(index: Int) {
        val safeIdx = index.coerceIn(0, presets.lastIndex)
        val preset = presets[safeIdx]
        val cur = _state.value
        if (safeIdx == presets.lastIndex) {
            _state.update { it.copy(selectedPresetIndex = safeIdx, fxEnabled = true) }
            SharedPlayerManager.setAudioEffectsActive(true)
            ensureDspMatchesFxState()
            applyCurrentSettingsToDsp()
            persist()
            return
        }

        val scale = (cur.maxBandLevelMb - cur.minBandLevelMb) / 2f
        val newBands = (0 until cur.bandCount).map { bandIdx ->
            val t = if (cur.bandCount <= 1) 0f else bandIdx.toFloat() / (cur.bandCount - 1)
            val wIdx = (t * (preset.bandWeights.size - 1)).roundToInt()
                .coerceIn(0, preset.bandWeights.lastIndex)
            (preset.bandWeights[wIdx] * scale).roundToInt()
                .coerceIn(cur.minBandLevelMb, cur.maxBandLevelMb)
        }
        val shouldEnable = safeIdx != 0 ||
            preset.bassStrength > 0 ||
            preset.virtualizerStrength > 0 ||
            preset.loudnessGainMb > 0
        _state.update {
            it.copy(
                fxEnabled = shouldEnable,
                selectedPresetIndex = safeIdx,
                bandLevelsMb = newBands,
                bassStrength = preset.bassStrength,
                virtualizerStrength = preset.virtualizerStrength,
                loudnessGainMb = preset.loudnessGainMb
            )
        }
        SharedPlayerManager.setAudioEffectsActive(shouldEnable)
        ensureDspMatchesFxState()
        applyCurrentSettingsToDsp()
        persist()
    }

    fun setBandLevel(bandIndex: Int, levelMb: Int) {
        val cur = _state.value
        if (bandIndex !in 0 until cur.bandCount) return
        val clamped = levelMb.coerceIn(cur.minBandLevelMb, cur.maxBandLevelMb)
        val updated = cur.bandLevelsMb.toMutableList().apply {
            while (size < cur.bandCount) add(0)
            this[bandIndex] = clamped
        }
        _state.update {
            it.copy(
                fxEnabled = true,
                selectedPresetIndex = presets.lastIndex, // Custom
                bandLevelsMb = updated
            )
        }
        SharedPlayerManager.setAudioEffectsActive(true)
        ensureDspMatchesFxState()
        applyCurrentSettingsToDsp()
        persist()
    }

    fun setBassStrength(strength: Int) {
        val clamped = strength.coerceIn(0, 1000)
        _state.update {
            it.copy(
                fxEnabled = true,
                selectedPresetIndex = presets.lastIndex,
                bassStrength = clamped
            )
        }
        SharedPlayerManager.setAudioEffectsActive(true)
        ensureDspMatchesFxState()
        applyCurrentSettingsToDsp()
        persist()
    }

    fun setVirtualizerStrength(strength: Int) {
        val clamped = strength.coerceIn(0, 1000)
        _state.update {
            it.copy(
                fxEnabled = true,
                selectedPresetIndex = presets.lastIndex,
                virtualizerStrength = clamped
            )
        }
        SharedPlayerManager.setAudioEffectsActive(true)
        ensureDspMatchesFxState()
        applyCurrentSettingsToDsp()
        persist()
    }

    fun setLoudnessGain(gainMb: Int) {
        val clamped = gainMb.coerceIn(0, 1000)
        _state.update {
            it.copy(
                fxEnabled = true,
                selectedPresetIndex = presets.lastIndex,
                loudnessGainMb = clamped
            )
        }
        SharedPlayerManager.setAudioEffectsActive(true)
        ensureDspMatchesFxState()
        applyCurrentSettingsToDsp()
        persist()
    }

    fun setUserVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        _state.update { it.copy(userVolume = clamped) }
        PlaybackStateHolder.updateUserVolume(clamped)
        persist()
    }

    fun resetToFlat() {
        val cur = _state.value
        _state.update {
            it.copy(
                fxEnabled = false,
                selectedPresetIndex = 0,
                bandLevelsMb = List(cur.bandCount) { 0 },
                bassStrength = 0,
                virtualizerStrength = 0,
                loudnessGainMb = 0
            )
        }
        SharedPlayerManager.setAudioEffectsActive(false)
        ensureDspMatchesFxState()
        persist()
    }

    @Synchronized
    private fun applyCurrentSettingsToDsp() {
        val s = _state.value
        val active = s.fxEnabled

        equalizer?.let { eq ->
            try {
                eq.enabled = active
                if (active) {
                    val bands = eq.numberOfBands.toInt()
                    for (b in 0 until minOf(bands, s.bandLevelsMb.size)) {
                        val lvl = s.bandLevelsMb[b].coerceIn(s.minBandLevelMb, s.maxBandLevelMb).toShort()
                        eq.setBandLevel(b.toShort(), lvl)
                    }
                }
            } catch (e: Exception) {
                Log.w("AudioFxManager", "Failed applying Equalizer settings", e)
            }
        }

        bassBoost?.let { bb ->
            try {
                bb.enabled = active && s.bassStrength > 0
                if (active && bb.strengthSupported) {
                    bb.setStrength(s.bassStrength.coerceIn(0, 1000).toShort())
                }
            } catch (e: Exception) {
                Log.w("AudioFxManager", "Failed applying BassBoost", e)
            }
        }

        virtualizer?.let { virt ->
            try {
                virt.enabled = active && s.virtualizerStrength > 0
                if (active && virt.strengthSupported) {
                    virt.setStrength(s.virtualizerStrength.coerceIn(0, 1000).toShort())
                }
            } catch (e: Exception) {
                Log.w("AudioFxManager", "Failed applying Virtualizer", e)
            }
        }

        loudnessEnhancer?.let { le ->
            try {
                le.enabled = active && s.loudnessGainMb > 0
                if (active) {
                    le.setTargetGain(s.loudnessGainMb.coerceIn(0, 1000))
                }
            } catch (e: Exception) {
                Log.w("AudioFxManager", "Failed applying LoudnessEnhancer", e)
            }
        }
    }

    private fun persist() {
        val ctx = appContext ?: return
        val s = _state.value
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_FX_ENABLED, s.fxEnabled)
            .putInt(KEY_PRESET_INDEX, s.selectedPresetIndex)
            .putString(KEY_BAND_LEVELS, s.bandLevelsMb.joinToString(","))
            .putInt(KEY_BASS, s.bassStrength)
            .putInt(KEY_VIRTUALIZER, s.virtualizerStrength)
            .putInt(KEY_LOUDNESS, s.loudnessGainMb)
            .putFloat(KEY_VOLUME, s.userVolume)
            .apply()
    }

    @Synchronized
    private fun releaseDspOnly() {
        try { equalizer?.release() } catch (_: Exception) {}
        try { bassBoost?.release() } catch (_: Exception) {}
        try { virtualizer?.release() } catch (_: Exception) {}
        try { loudnessEnhancer?.release() } catch (_: Exception) {}
        equalizer = null
        bassBoost = null
        virtualizer = null
        loudnessEnhancer = null
        currentSessionId = 0
    }

    @Synchronized
    fun release() {
        releaseDspOnly()
        _state.update { it.copy(attachedSessionId = 0) }
    }
}
