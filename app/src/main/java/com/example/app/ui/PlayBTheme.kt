package com.example.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val AmoledBlack = Color(0xFF000000)
val DarkSurface = Color(0xFF121212)
val DarkBorder = Color(0xFF262626)
val AccentGreen = Color(0xFF1DB954)
val ErrorRed = Color(0xFFFF453A)

private val PlayBColorScheme = darkColorScheme(
    primary = AccentGreen,
    onPrimary = AmoledBlack,
    background = AmoledBlack,
    surface = DarkSurface,
    onBackground = Color.White,
    onSurface = Color.White,
    outline = DarkBorder,
    error = ErrorRed
)

@Composable
fun PlayBTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = PlayBColorScheme,
        content = content
    )
}
