package com.example.imageorganizer.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkColorScheme = darkColorScheme(
    primary = BrandBlueOnDark,
    onPrimary = InkDark,
    primaryContainer = BrandBlueDark,
    onPrimaryContainer = InkDark,
    secondary = MutedDark,
    onSecondary = InkDark,
    secondaryContainer = SurfaceDark,
    onSecondaryContainer = InkDark,
    tertiary = SuccessGreen,
    background = CanvasDark,
    onBackground = InkDark,
    surface = SurfaceDark,
    onSurface = InkDark,
    surfaceVariant = CanvasDark,
    onSurfaceVariant = MutedDark,
    outline = BorderDark,
    error = DangerRed,
    onError = Color.White
)

private val LightColorScheme = lightColorScheme(
    primary = BrandBlue,
    onPrimary = Color.White,
    primaryContainer = BrandBlueLight,
    onPrimaryContainer = BrandBlueDark,
    secondary = MutedLight,
    onSecondary = Color.White,
    secondaryContainer = CanvasLight,
    onSecondaryContainer = InkLight,
    tertiary = SuccessGreen,
    background = CanvasLight,
    onBackground = InkLight,
    surface = SurfaceLight,
    onSurface = InkLight,
    surfaceVariant = CanvasLight,
    onSurfaceVariant = MutedLight,
    outline = BorderLight,
    error = DangerRed,
    onError = Color.White
)

@Composable
fun ImageOrganizerTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    // 默认关闭动态取色，保持品牌蓝在不同手机上一致（设置页暂无动态取色开关）。
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}
