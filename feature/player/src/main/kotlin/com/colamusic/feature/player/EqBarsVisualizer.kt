package com.colamusic.feature.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Battery-friendly procedural EQ visualizer.
 *
 * Frame ticking stops completely when [isPlaying] is false, and phase/amplitude
 * state is read exclusively inside the Canvas draw phase (zero recompositions
 * per frame).
 */
@Composable
fun EqBarsVisualizer(
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    barColor: Color = MaterialTheme.colorScheme.primary,
    accentColor: Color = MaterialTheme.colorScheme.secondary,
) {
    val phaseState = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isPlaying) {
        if (!isPlaying) return@LaunchedEffect
        var lastNanos = 0L
        val twoPi = (2.0 * PI).toFloat()
        val speedRadPerSec = twoPi / 2.6f
        while (true) {
            withFrameNanos { now ->
                if (lastNanos != 0L) {
                    val dt = ((now - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    phaseState.floatValue = (phaseState.floatValue + dt * speedRadPerSec) % twoPi
                }
                lastNanos = now
            }
        }
    }

    val ampState = animateFloatAsState(
        targetValue = if (isPlaying) 1f else 0.12f,
        animationSpec = tween(420),
        label = "eq-amp",
    )

    val seeds = remember { (0 until BAR_COUNT).map { it * 0.63f + (it % 3) * 0.21f } }

    Canvas(modifier = modifier) {
        val phaseNow = phaseState.floatValue
        val ampNow = ampState.value
        val gap = 3.dp.toPx()
        val totalGap = gap * (BAR_COUNT - 1)
        val barW = ((size.width - totalGap) / BAR_COUNT).coerceAtLeast(2f)
        val maxH = size.height
        val barBrush = Brush.verticalGradient(
            colors = listOf(accentColor.copy(alpha = 0.9f), barColor.copy(alpha = 0.75f)),
        )
        for (i in 0 until BAR_COUNT) {
            val seed = seeds[i]
            val frequency = 1f + (i % 4) * 0.22f
            val radiansArg = (phaseNow * frequency).toDouble() + seed.toDouble()
            // Bell-curve envelope so edges taper elegantly like modern audio waveforms
            val normPos = (i.toFloat() / (BAR_COUNT - 1)) * 2f - 1f
            val envelope = 1f - (normPos * normPos * 0.42f)
            val raw = (sin(radiansArg).toFloat() * 0.5f + 0.5f) * envelope
            val h = (abs(raw) * maxH * ampNow).coerceAtLeast(maxH * 0.08f)
            val x = i * (barW + gap)
            val y = (maxH - h) / 2f
            drawRoundRect(
                brush = barBrush,
                topLeft = Offset(x, y),
                size = Size(barW, h),
                cornerRadius = CornerRadius(barW / 2f, barW / 2f),
            )
        }
    }
}

private const val BAR_COUNT = 32
