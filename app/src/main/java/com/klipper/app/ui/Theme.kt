package com.klipper.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Scheme = darkColorScheme(
    primary = Color(0xFFB39DFF),
    onPrimary = Color(0xFF1B0B4D),
    background = Color(0xFF0F0F14),
    surface = Color(0xFF181821),
    surfaceVariant = Color(0xFF22222E),
    onBackground = Color(0xFFECECF4),
    onSurface = Color(0xFFECECF4)
)

@Composable
fun KlipperTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = Scheme, content = content)
