package com.yousef.voiceassistant.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val scheme = darkColorScheme(
    primary = Color(0xFF6FB6F5),
    onPrimary = Color(0xFF06121F),
    background = Color.Black,
    onBackground = Color.White,
    surface = Color(0xFF0B0B0D),
    onSurface = Color.White,
    secondary = Color(0xFF9FC4EE),
)

@Composable
fun VoiceTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, content = content)
}
