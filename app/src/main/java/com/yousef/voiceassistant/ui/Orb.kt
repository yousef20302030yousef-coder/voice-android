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
    val topMid: Color,
    val low: Color,
    val bottom: Color,
    val glow: Color,
)

private fun palette(e: Emotion): Palette = when (e) {
    Emotion.CALM -> Palette(
        Color(0xFF4E8BD8), Color(0xFF9CC6F2), Color(0xFFD6E7FA), Color(0xFF9FC0EA), Color(0xFF8CC3F5),
    )
    Emotion.HAPPY -> Palette(
        Color(0xFF5AA9E8), Color(0xFFB7DBF7), Color(0xFFFFEBD2), Color(0xFFD9C6A8), Color(0xFFFFD79A),
    )
    Emotion.EXCITED -> Palette(
        Color(0xFF4FB6F2), Color(0xFFA6E0FA), Color(0xFFE6F9FF), Color(0xFF8FD0F0), Color(0xFF7FE0FF),
    )
    Emotion.SAD -> Palette(
        Color(0xFF4A6C90), Color(0xFF9FB4CB), Color(0xFFC9D6E4), Color(0xFF7C93AB), Color(0xFF6C87A3),
    )
    Emotion.THINKING -> Palette(
        Color(0xFF6E86D6), Color(0xFFAFBDF2), Color(0xFFE3E8FF), Color(0xFF98A6DE), Color(0xFF9AA8F0),
    )
}

/**
 * The gradient sphere from the reference shot: deep blue at the top, a bright
 * white band across the middle, pale blue at the bottom. It breathes slowly,
 * swells with the live microphone level, and follows a speech-shaped envelope
 * while the assistant is talking.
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
        val base = size.minDimension / 2f * 0.94f
        val r = base * breath * (1f + amp * 0.05f)

        // soft halo
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(pal.glow.copy(alpha = 0.16f + 0.26f * amp), Color.Transparent),
                center = c,
                radius = r * 1.45f,
            ),
            radius = r * 1.45f,
            center = c,
        )

        // body: vertical sky gradient, exactly like the reference sphere
        drawCircle(
            brush = Brush.verticalGradient(
                colorStops = arrayOf(
                    0.00f to pal.top,
                    0.22f to pal.topMid,
                    0.44f to Color.White,
                    0.56f to Color.White,
                    0.80f to pal.low,
                    1.00f to pal.bottom,
                ),
                startY = c.y - r,
                endY = c.y + r,
            ),
            radius = r,
            center = c,
        )

        // top-left light source
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color.White.copy(alpha = 0.42f), Color.Transparent),
                center = Offset(c.x - r * 0.36f, c.y - r * 0.46f),
                radius = r * 0.62f,
            ),
            radius = r,
            center = c,
        )

        // edge shading so it reads as a sphere, not a flat disc
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0.62f to Color.Transparent,
                    1.00f to pal.bottom.copy(alpha = 0.32f),
                ),
                center = c,
                radius = r,
            ),
            radius = r,
            center = c,
        )

        // rim
        drawCircle(
            color = Color.White.copy(alpha = 0.16f + 0.14f * amp),
            radius = r,
            center = c,
            style = Stroke(width = r * 0.018f),
        )

        // level ring
        if (amp > 0.03f) {
            drawCircle(
                color = pal.glow.copy(alpha = 0.28f * amp),
                radius = r * (1.03f + amp * 0.26f),
                center = c,
                style = Stroke(width = r * 0.012f),
            )
        }
    }
}
