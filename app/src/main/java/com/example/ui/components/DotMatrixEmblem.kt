package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.ui.theme.NightDotInner
import com.example.ui.theme.NightDotOuter
import com.example.ui.theme.WarmGold
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Geometric concentric dot-matrix emblem matching Nightband's adaptive launcher icon
 * (1 center + 6 inner + 12 outer dots with Signal Red beacon highlight).
 */
@Composable
fun DotMatrixEmblem(
    modifier: Modifier = Modifier,
    innerDotColor: Color = NightDotInner,
    outerDotColor: Color = NightDotOuter,
    accentDotColor: Color = WarmGold
) {
    Canvas(modifier = modifier) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val maxR = minOf(cx, cy) * 0.88f

        // Center dot
        drawCircle(color = innerDotColor, radius = maxR * 0.115f, center = Offset(cx, cy))

        // Inner 6-dot ring
        val innerR = maxR * 0.42f
        for (i in 0 until 6) {
            val angle = Math.toRadians((i * 60.0) - 90.0)
            val x = cx + (innerR * cos(angle)).toFloat()
            val y = cy + (innerR * sin(angle)).toFloat()
            drawCircle(color = innerDotColor, radius = maxR * 0.095f, center = Offset(x, y))
        }

        // Outer 12-dot ring with Signal Red beacon at 12 o'clock
        val outerR = maxR * 0.82f
        for (i in 0 until 12) {
            val angle = Math.toRadians((i * 30.0) - 90.0)
            val x = cx + (outerR * cos(angle)).toFloat()
            val y = cy + (outerR * sin(angle)).toFloat()
            val isBeacon = i == 0
            drawCircle(
                color = if (isBeacon) accentDotColor else outerDotColor,
                radius = if (isBeacon) maxR * 0.105f else maxR * 0.08f,
                center = Offset(x, y)
            )
        }
    }
}

/**
 * Concentric dot-matrix tuning ring surrounding a zero-allocation 30 FPS vertical spectrum
 * display for the full player view.
 */
@Composable
fun TunerDialVisualizer(
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    innerDotColor: Color = NightDotInner,
    accentColor: Color = WarmGold
) {
    val barCount = 13
    val currentHeights = remember { FloatArray(barCount) { 0.16f } }
    val targetHeights = remember { FloatArray(barCount) { 0.16f } }
    var frameTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(isPlaying) {
        var step = 0
        while (true) {
            if (isPlaying) {
                if (step % 3 == 0) {
                    for (i in 0 until barCount) {
                        val centerWeight = 1f - (abs(i - barCount / 2f) / (barCount / 2f)) * 0.35f
                        targetHeights[i] = (Random.nextFloat() * 0.72f + 0.22f) * centerWeight
                    }
                }
                for (i in 0 until barCount) {
                    currentHeights[i] += (targetHeights[i] - currentHeights[i]) * 0.38f
                }
                step++
            } else {
                for (i in 0 until barCount) {
                    currentHeights[i] += (0.14f - currentHeights[i]) * 0.25f
                }
            }
            frameTick++
            delay(33L)
        }
    }

    Box(
        modifier = modifier.size(210.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            @Suppress("UNUSED_VARIABLE")
            val tick = frameTick
            val cx = size.width / 2f
            val cy = size.height / 2f
            val radii = listOf(0.46f, 0.39f, 0.32f)
            val counts = listOf(36, 30, 24)
            radii.forEachIndexed { ringIdx, rFactor ->
                val r = size.minDimension * rFactor
                val count = counts[ringIdx]
                for (i in 0 until count) {
                    val a = Math.toRadians(i * (360.0 / count) - 90.0)
                    val x = cx + (r * cos(a)).toFloat()
                    val y = cy + (r * sin(a)).toFloat()
                    val isBeacon = i == 0
                    val pulse = if (isPlaying) {
                        0.28f + 0.45f * ((sin((frameTick * 0.09) + i * 0.35 + ringIdx).toFloat() + 1f) / 2f)
                    } else {
                        0.30f + 0.30f * ((i % 3) / 2f)
                    }
                    drawCircle(
                        color = if (isBeacon) accentColor else innerDotColor.copy(alpha = pulse),
                        radius = if (isBeacon) 3.8.dp.toPx() else 2.2.dp.toPx(),
                        center = Offset(x, y)
                    )
                }
            }
        }

        Canvas(
            modifier = Modifier
                .size(104.dp, 58.dp)
        ) {
            @Suppress("UNUSED_VARIABLE")
            val tick = frameTick
            val slotW = size.width / barCount
            val barW = (slotW * 0.56f).coerceAtLeast(3f)
            val radius = barW / 2f
            for (i in 0 until barCount) {
                val frac = currentHeights[i].coerceIn(0.10f, 1f)
                val barH = frac * size.height
                val left = i * slotW + (slotW - barW) / 2f
                val top = (size.height - barH) / 2f
                val isAccent = i == 4 || i == 6 || i == 9
                drawRoundRect(
                    color = if (isAccent) accentColor else innerDotColor.copy(alpha = if (isPlaying) 0.9f else 0.35f),
                    topLeft = Offset(left, top),
                    size = Size(barW, barH),
                    cornerRadius = CornerRadius(radius, radius)
                )
            }
        }
    }
}
