package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.ui.theme.WarmGold
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.random.Random

/**
 * Lightweight Canvas frequency bar animation strictly throttled to 30 FPS (33ms interval)
 * with zero per-frame heap allocations for 128MB RAM compliance.
 */
@Composable
fun AudioVisualizerView(
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    barColor: Color = WarmGold
) {
    val barCount = 24
    val currentHeights = remember { FloatArray(barCount) { 0.14f } }
    val targetHeights = remember { FloatArray(barCount) { 0.14f } }
    var frameTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(isPlaying) {
        var step = 0
        while (true) {
            if (isPlaying) {
                if (step % 3 == 0) {
                    for (i in 0 until barCount) {
                        val centerWeight = 1f - (abs(i - barCount / 2f) / (barCount / 2f)) * 0.35f
                        targetHeights[i] = (Random.nextFloat() * 0.78f + 0.18f) * centerWeight
                    }
                }
                for (i in 0 until barCount) {
                    currentHeights[i] += (targetHeights[i] - currentHeights[i]) * 0.38f
                }
                step++
            } else {
                for (i in 0 until barCount) {
                    currentHeights[i] += (0.10f - currentHeights[i]) * 0.25f
                }
            }
            frameTick++
            // Strictly throttled to 30 FPS (33ms frame interval)
            delay(33L)
        }
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(64.dp)
    ) {
        // Read frameTick inside draw scope so only Canvas redraws at 30 FPS without recomposing parent
        @Suppress("UNUSED_VARIABLE")
        val tick = frameTick
        val canvasWidth = size.width
        val canvasHeight = size.height
        val slotWidth = canvasWidth / barCount
        val barWidth = (slotWidth * 0.56f).coerceAtLeast(3f)
        val radius = barWidth / 2f

        for (i in 0 until barCount) {
            val fraction = currentHeights[i].coerceIn(0.08f, 1f)
            val barHeight = fraction * canvasHeight
            val left = i * slotWidth + (slotWidth - barWidth) / 2f
            val top = (canvasHeight - barHeight) / 2f
            val distanceFromCenter = abs(i - barCount / 2f) / (barCount / 2f)
            val alpha = (1f - distanceFromCenter * 0.45f).coerceIn(0.4f, 1f)

            drawRoundRect(
                color = barColor.copy(alpha = if (isPlaying) alpha else 0.3f),
                topLeft = Offset(left, top),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(radius, radius)
            )
        }
    }
}
