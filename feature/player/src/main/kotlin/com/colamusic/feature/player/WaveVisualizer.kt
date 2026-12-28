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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

/**
 * Procedural sine-wave visualizer — stops ticking when paused, reads frame
 * state in Canvas draw phase, uses proper dp-to-px scaling, and reuses a
 * single Path allocation.
 */
@Composable
fun WaveVisualizer(
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    baseColor: Color = MaterialTheme.colorScheme.primary,
    accentColor: Color = MaterialTheme.colorScheme.secondary,
) {
    val phaseState = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isPlaying) {
        if (!isPlaying) return@LaunchedEffect
        var lastNanos = 0L
        val twoPi = (2.0 * PI).toFloat()
        val speedRadPerSec = twoPi / 4.0f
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
        targetValue = if (isPlaying) 1f else 0.15f,
        animationSpec = tween(500),
        label = "wave-amp",
    )

    val reusablePath = remember { Path() }

    Canvas(modifier = modifier) {
        val time = phaseState.floatValue
        val amp = ampState.value
        drawSineWave(
            path = reusablePath,
            phase = time,
            amplitudeFactor = amp * 0.55f,
            frequency = 1.4f,
            strokeWidthPx = 2.5.dp.toPx(),
            color = baseColor.copy(alpha = 0.55f),
        )
        drawSineWave(
            path = reusablePath,
            phase = -time * 0.75f + 1.3f,
            amplitudeFactor = amp * 0.42f,
            frequency = 2.1f,
            strokeWidthPx = 1.75.dp.toPx(),
            color = accentColor.copy(alpha = 0.50f),
        )
        drawSineWave(
            path = reusablePath,
            phase = time * 0.5f + 2.7f,
            amplitudeFactor = amp * 0.30f,
            frequency = 3.3f,
            strokeWidthPx = 1.25.dp.toPx(),
            color = baseColor.copy(alpha = 0.35f),
        )
    }
}

private fun DrawScope.drawSineWave(
    path: Path,
    phase: Float,
    amplitudeFactor: Float,
    frequency: Float,
    strokeWidthPx: Float,
    color: Color,
) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    val midY = h / 2f
    val maxAmp = (h / 2f) * amplitudeFactor
    val step = 6f
    path.reset()
    path.moveTo(0f, midY)
    var x = 0f
    while (x <= w) {
        val t = x / w
        val y = midY + sin((t * 2f * PI.toFloat() * frequency) + phase) * maxAmp
        path.lineTo(x, y)
        x += step
    }
    drawPath(
        path = path,
        color = color,
        style = Stroke(width = strokeWidthPx, cap = StrokeCap.Round),
    )
}
