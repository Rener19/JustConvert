package com.justconvert.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object JustConvertColors {
    val Bg = Color(0xFF12171E)
    val SurfaceDark = Color(0xFF161C24)
    val Surface = Color(0xFF1B222C)
    val SurfaceHover = Color(0xFF232C39)
    val SurfaceActive = Color(0xFF0E1319)
    val Border = Color(0xFF2A3442)
    val BorderStrong = Color(0xFF344152)
    val Teal = Color(0xFF1684B4)
    val TealDeep = Color(0xFF0F6A91)
    val Orange = Color(0xFFF27121)
    val OrangeBright = Color(0xFFFF8A3D)
    val TextPrimary = Color(0xFFF0F4F8)
    val TextSecondary = Color(0xFFA8B5C4)
    val TextMuted = Color(0xFF7D8C9F)
    val Track = Color(0xFF222B37)
    val Success = Color(0xFF4ADE80)
    val Error = Color(0xFFF87171)

    val BrandGradient = Brush.horizontalGradient(listOf(TealDeep, Orange))
    val BrandGradientPressed = Brush.horizontalGradient(listOf(Teal, OrangeBright))
}

private val JustConvertDarkScheme = darkColorScheme(
    primary = JustConvertColors.Teal,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF133A4F),
    onPrimaryContainer = Color(0xFFCDEEFF),
    secondary = JustConvertColors.Orange,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFF4B2812),
    onSecondaryContainer = Color(0xFFFFDCC4),
    tertiary = JustConvertColors.Success,
    onTertiary = Color(0xFF072913),
    background = JustConvertColors.Bg,
    onBackground = JustConvertColors.TextPrimary,
    surface = JustConvertColors.SurfaceDark,
    onSurface = JustConvertColors.TextPrimary,
    surfaceVariant = JustConvertColors.Surface,
    onSurfaceVariant = JustConvertColors.TextSecondary,
    surfaceContainerLowest = JustConvertColors.SurfaceActive,
    surfaceContainerLow = JustConvertColors.SurfaceDark,
    surfaceContainer = JustConvertColors.Surface,
    surfaceContainerHigh = JustConvertColors.SurfaceHover,
    surfaceContainerHighest = Color(0xFF2B3646),
    outline = JustConvertColors.BorderStrong,
    outlineVariant = JustConvertColors.Border,
    error = JustConvertColors.Error,
    onError = Color(0xFF3B090B),
    errorContainer = Color(0xFF471619),
    onErrorContainer = Color(0xFFFFDAD9),
)

val TabularNumeralStyle = TextStyle(
    fontFeatureSettings = "tnum",
)

private val JustConvertTypography = Typography(
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.2).sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
)

@Composable
fun JustConvertTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = JustConvertDarkScheme,
        typography = JustConvertTypography,
        content = content,
    )
}
