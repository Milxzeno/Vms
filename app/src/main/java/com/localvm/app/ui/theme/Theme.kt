package com.localvm.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object LocalVmColors {
    val Canvas = Color(0xFF0B0F17)
    val Surface = Color(0xFF121826)
    val SurfaceElevated = Color(0xFF182032)
    val BorderSubtle = Color(0xFF232D42)
    val BlueAccent = Color(0xFF3B82F6)
    val VioletAccent = Color(0xFF8B5CF6)
    val TextPrimary = Color(0xFFF1F5F9)
    val TextSecondary = Color(0xFF94A3B8)
    val StatusGreen = Color(0xFF22C55E)
    val StatusAmber = Color(0xFFF59E0B)
    val StatusRed = Color(0xFFEF4444)
}

private val LocalVmDarkColorScheme = darkColorScheme(
    primary = LocalVmColors.BlueAccent,
    onPrimary = Color.White,
    secondary = LocalVmColors.VioletAccent,
    onSecondary = Color.White,
    background = LocalVmColors.Canvas,
    onBackground = LocalVmColors.TextPrimary,
    surface = LocalVmColors.Surface,
    onSurface = LocalVmColors.TextPrimary,
    surfaceVariant = LocalVmColors.SurfaceElevated,
    onSurfaceVariant = LocalVmColors.TextSecondary,
    outline = LocalVmColors.BorderSubtle,
    error = LocalVmColors.StatusRed
)

private val LocalVmTypography = Typography(
    headlineSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.2).sp
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp
    )
)

@Composable
fun LocalVmTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LocalVmDarkColorScheme,
        typography = LocalVmTypography,
        content = content
    )
}
