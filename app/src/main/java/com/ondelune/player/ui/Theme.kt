package com.ondelune.player.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

@Composable
fun OndeluneTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFFFFB547),
            background = Color(0xFF0A0908),
            surface = Color(0xFF141110),
            onPrimary = Color(0xFF1A120B),
            onBackground = Color(0xFFF3E9DC),
            onSurface = Color(0xFFF3E9DC),
        ),
        content = content,
    )
}
