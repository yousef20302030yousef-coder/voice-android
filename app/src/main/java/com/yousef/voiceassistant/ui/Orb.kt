package com.yousef.voiceassistant.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import com.yousef.voiceassistant.data.Emotion
import kotlinx.coroutines.delay
import kotlin.math.sin

private data class Palette(
    val top: Color,
    val mid: Color,
    val low: Color,
    val bottom: Color,
    val glow: Color,
)

private fun palette(e: Emotion): Palette = when (e) {
    Emotion.CALM -> Palette(
        Color(0xFF6FB6F5), Color(0xFFFFFFFF), Color(0xFFDCEBFF), Color(0xFF9FC4EE), Color(0xFF7FC0F8),
    )
    Emotion.HAPPY -> Palette(
        Color(0xFF7FD1FF), Color(0xFFFFFFFF), Color(0xFFFFE7C2), Color(0xFFA8C9F0), Color(0xFFFFD9A0),
    )
    Emotion.EXCITED -> Palette(
        Color(0xFF5FC8FF), Color(0xFFEAFBFF), Color(0xFFFFF1D6), Color(0xFF8FD0F5), Color(0xFF8FE3FF),
    )
    Emotion.SAD -> Palette(
        Color(0xFF5A7FA8), Color(0xFFC9D6E6), Color(0xFF93A7C0), Color(0xFF6D86A4), Color(0xFF7C99B8),
    )
    Emotion.THINKING -> Palette(
        Color(0xFF8FA8F5), Color(0xFFF2F5FF), Color(0xFFDDE4FF), Color(0xFF9DB0E8), Color(0xFFA9B8FF),
    )
}

/**
 * The gradient sphere from the reference shot. It breathes slowly, swells with
 * the live microphone level, and follows a speech-shaped envelope while talking.
 */
@Composable
fun Orb(
    emotion: Emotion,
    level: Float,
    speaking: Boolean,
    modifier: Modifier = Modifier,
) {
    val pal = palette(emotion)
    val transition = rememberInfiniteTransition(label = "orb")
    val breath by transition.animateFloat(
        initialValue = 0.965f,
        targetValue = 1.045f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "breath",
    )

    val amp by produceState(initialValue = 0f, speaking, level) {
        if (!speaking) {
            value = level
            return@produceState
        }
        var t = 0f
        while (true) {
            t += 0.055f
            val v = 0.42f + 0.30f * sin(t * 7.3f) + 0.16f * sin(t * 13.1f + 1.7f)
            value = v.coerceIn(0.08f, 1f)
            delay(45)
        }
    }

    Canvas(modifier) {
        val c = Offset(size.width / 2f, size.height / 2f)
        val base = size.minDimension / 2f * 0.92f
        val r = base * breath * (1f + amp * 0.05f)

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(pal.glow.copy(alpha = 0.20f + 0.30f * amp), Color.Transparent),
                center = c,
                radius = r * 1.5f,
            ),
            radius = r * 1.5f,
            center = c,
        )

        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0.00f to pal.top,
                    0.40f to pal.mid,
                    0.74f to pal.low,
                    1.00f to pal.bottom,
                ),
                center = Offset(c.x - r * 0.06f, c.y - r * 0.32f),
                radius = r * 1.62f,
            ),
            radius = r,
            center = c,
        )

        drawCircle(
            color = Color.White.copy(alpha = 0.10f + 0.12f * amp),
            radius = r,
            center = c,
            style = Stroke(width = r * 0.022f),
        )

        if (amp > 0.03f) {
            drawCircle(
                color = pal.top.copy(alpha = 0.30f * amp),
                radius = r * (1.04f + amp * 0.30f),
                center = c,
                style = Stroke(width = r * 0.014f),
            )
        }
    }
}
