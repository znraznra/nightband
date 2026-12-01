package com.example.audio

import android.content.Context
import android.os.CountDownTimer
import com.example.service.PlaybackStateHolder
import com.example.service.RadioPlayerService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object SleepTimerManager {
    private var countDownTimer: CountDownTimer? = null

    private val _remainingTimeMs = MutableStateFlow(0L)
    val remainingTimeMs: StateFlow<Long> = _remainingTimeMs.asStateFlow()

    private val _isTimerActive = MutableStateFlow(false)
    val isTimerActive: StateFlow<Boolean> = _isTimerActive.asStateFlow()

    fun startTimer(context: Context, durationMinutes: Long) {
        cancelTimer()
        val appContext = context.applicationContext
        val durationMs = durationMinutes * 60 * 1000L
        _isTimerActive.value = true
        _remainingTimeMs.value = durationMs

        countDownTimer = object : CountDownTimer(durationMs, 1000L) {
            override fun onTick(millisUntilFinished: Long) {
                _remainingTimeMs.value = millisUntilFinished
                // Fade out volume smoothly over the final 30 seconds
                if (millisUntilFinished <= 30_000L) {
                    val fadeFactor = (millisUntilFinished / 30_000f).coerceIn(0f, 1f)
                    PlaybackStateHolder.updateSleepFade(fadeFactor)
                }
            }

            override fun onFinish() {
                _isTimerActive.value = false
                _remainingTimeMs.value = 0L
                RadioPlayerService.stopPlayback(appContext)
                PlaybackStateHolder.updateSleepFade(1.0f)
            }
        }.start()
    }

    fun cancelTimer() {
        countDownTimer?.cancel()
        countDownTimer = null
        _isTimerActive.value = false
        _remainingTimeMs.value = 0L
        PlaybackStateHolder.updateSleepFade(1.0f)
    }
}
