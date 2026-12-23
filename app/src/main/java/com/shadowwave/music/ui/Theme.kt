package com.shadowwave.music.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Classic, unique, stylish: charcoal + gold + emerald, serif display type.
 * Deliberately not a clone of any existing music app's branding.
 */
object ShadowColors {
    val Charcoal = Color(0xFF121212)
    val Surface = Color(0xFF1C1C1E)
    val SurfaceRaised = Color(0xFF26262A)
    val Gold = Color(0xFFC9A227)
    val Emerald = Color(0xFF1F7A5C)
    val Ivory = Color(0xFFF2EDE3)
    val Muted = Color(0xFFA8A29E)
}

private val scheme = darkColorScheme(
    primary = ShadowColors.Gold,
    secondary = ShadowColors.Emerald,
    background = ShadowColors.Charcoal,
    surface = ShadowColors.Surface,
    surfaceVariant = ShadowColors.SurfaceRaised,
    onPrimary = Color(0xFF1A1503),
    onBackground = ShadowColors.Ivory,
    onSurface = ShadowColors.Ivory,
    onSurfaceVariant = ShadowColors.Muted
)

private val typography = Typography(
    displayLarge = TextStyle(
        fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 40.sp
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 28.sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold, fontSize = 22.sp
    ),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
    bodyMedium = TextStyle(fontSize = 14.sp),
    bodySmall = TextStyle(fontSize = 12.sp),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium)
)

@Composable
fun ShadowWaveTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, typography = typography, content = content)
}
