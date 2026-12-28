package com.colamusic.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

enum class AppearanceMode(val displayName: String) {
    System("跟随系统"),
    Dark("深色"),
    Light("浅色"),
}

private fun colaDarkScheme(
    primary: Color,
    onPrimary: Color = Color.White,
    primaryContainer: Color,
    onPrimaryContainer: Color,
    secondary: Color,
    tertiary: Color,
    background: Color,
    surface: Color,
    surfaceLow: Color,
    surfaceDefault: Color,
    surfaceHigh: Color,
    surfaceHighest: Color,
    surfaceVariant: Color,
    outline: Color,
    outlineVariant: Color,
): ColorScheme = darkColorScheme(
    primary = primary,
    onPrimary = onPrimary,
    primaryContainer = primaryContainer,
    onPrimaryContainer = onPrimaryContainer,
    secondary = secondary,
    onSecondary = Color(0xFF141418),
    secondaryContainer = surfaceHigh,
    onSecondaryContainer = Color(0xFFEBEBF0),
    tertiary = tertiary,
    onTertiary = Color(0xFF141418),
    background = background,
    onBackground = Color(0xFFF3F3F7),
    surface = surface,
    onSurface = Color(0xFFF3F3F7),
    surfaceVariant = surfaceVariant,
    onSurfaceVariant = Color(0xFFA8A8B3),
    surfaceContainerLowest = background,
    surfaceContainerLow = surfaceLow,
    surfaceContainer = surfaceDefault,
    surfaceContainerHigh = surfaceHigh,
    surfaceContainerHighest = surfaceHighest,
    outline = outline,
    outlineVariant = outlineVariant,
    error = Color(0xFFFF6B6B),
    onError = Color(0xFF2B0000),
    errorContainer = Color(0xFF5C1515),
    onErrorContainer = Color(0xFFFFDAD6),
)

private fun colaLightScheme(
    primary: Color,
    primaryContainer: Color,
    onPrimaryContainer: Color,
    secondary: Color,
    tertiary: Color,
    tintBg: Color = Color(0xFFFAFAFC),
    tintSurface: Color = Color(0xFFFFFFFF),
    tintLow: Color = Color(0xFFF4F4F7),
    tintDefault: Color = Color(0xFFEEEEF3),
    tintHigh: Color = Color(0xFFE6E6EC),
    tintHighest: Color = Color(0xFFDCDCE4),
): ColorScheme = lightColorScheme(
    primary = primary,
    onPrimary = Color.White,
    primaryContainer = primaryContainer,
    onPrimaryContainer = onPrimaryContainer,
    secondary = secondary,
    onSecondary = Color.White,
    secondaryContainer = tintHigh,
    onSecondaryContainer = Color(0xFF1A1A20),
    tertiary = tertiary,
    onTertiary = Color.White,
    background = tintBg,
    onBackground = Color(0xFF141419),
    surface = tintSurface,
    onSurface = Color(0xFF141419),
    surfaceVariant = tintDefault,
    onSurfaceVariant = Color(0xFF5D5D6A),
    surfaceContainerLowest = tintSurface,
    surfaceContainerLow = tintLow,
    surfaceContainer = tintDefault,
    surfaceContainerHigh = tintHigh,
    surfaceContainerHighest = tintHighest,
    outline = Color(0xFF8C8C99),
    outlineVariant = Color(0xFFD6D6DF),
    error = Color(0xFFD32F2F),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
)

/**
 * Named palette the user can pick. Each carries complete dark + light tonal
 * surface hierarchies so no Material 3 default lavender/purple bleeds through.
 */
enum class ColaPalette(
    val displayName: String,
    val dark: ColorScheme,
    val light: ColorScheme,
    val backdropTop: Color,
) {
    ColaRed(
        displayName = "可乐红",
        dark = colaDarkScheme(
            primary = Color(0xFFEA3E4C),
            primaryContainer = Color(0xFF6A101B),
            onPrimaryContainer = Color(0xFFFFDAD9),
            secondary = Color(0xFFFFB86C),
            tertiary = Color(0xFFFFC7CE),
            background = Color(0xFF0A0A0D),
            surface = Color(0xFF111116),
            surfaceLow = Color(0xFF15151B),
            surfaceDefault = Color(0xFF1B1B22),
            surfaceHigh = Color(0xFF23232C),
            surfaceHighest = Color(0xFF2D2D38),
            surfaceVariant = Color(0xFF222026),
            outline = Color(0xFF55535E),
            outlineVariant = Color(0xFF2F2D36),
        ),
        light = colaLightScheme(
            primary = Color(0xFFD92B3A),
            primaryContainer = Color(0xFFFFDADD),
            onPrimaryContainer = Color(0xFF410008),
            secondary = Color(0xFFE07A2F),
            tertiary = Color(0xFFC25E6D),
        ),
        backdropTop = Color(0xFF220D13),
    ),
    OceanBlue(
        displayName = "海洋蓝",
        dark = colaDarkScheme(
            primary = Color(0xFF4FC3F7),
            onPrimary = Color(0xFF002436),
            primaryContainer = Color(0xFF004C73),
            onPrimaryContainer = Color(0xFFCFE8FF),
            secondary = Color(0xFF80DEEA),
            tertiary = Color(0xFFB3E5FC),
            background = Color(0xFF060E14),
            surface = Color(0xFF0B1620),
            surfaceLow = Color(0xFF0F1C28),
            surfaceDefault = Color(0xFF152534),
            surfaceHigh = Color(0xFF1C3042),
            surfaceHighest = Color(0xFF253C52),
            surfaceVariant = Color(0xFF172633),
            outline = Color(0xFF496278),
            outlineVariant = Color(0xFF24384A),
        ),
        light = colaLightScheme(
            primary = Color(0xFF0277BD),
            primaryContainer = Color(0xFFD0ECFF),
            onPrimaryContainer = Color(0xFF00223A),
            secondary = Color(0xFF00838F),
            tertiary = Color(0xFF26A69A),
            tintBg = Color(0xFFF7FAFC),
            tintLow = Color(0xFFEEF4F8),
            tintDefault = Color(0xFFE5EEF4),
            tintHigh = Color(0xFFDCE7F0),
            tintHighest = Color(0xFFD0DFE9),
        ),
        backdropTop = Color(0xFF0A1D2C),
    ),
    ForestGreen(
        displayName = "森林绿",
        dark = colaDarkScheme(
            primary = Color(0xFF66BB6A),
            onPrimary = Color(0xFF042608),
            primaryContainer = Color(0xFF1E5623),
            onPrimaryContainer = Color(0xFFCFEFD0),
            secondary = Color(0xFFA5D6A7),
            tertiary = Color(0xFFC8E6C9),
            background = Color(0xFF080F09),
            surface = Color(0xFF0F1811),
            surfaceLow = Color(0xFF132016),
            surfaceDefault = Color(0xFF19291D),
            surfaceHigh = Color(0xFF213426),
            surfaceHighest = Color(0xFF2B4131),
            surfaceVariant = Color(0xFF1B281E),
            outline = Color(0xFF4C6652),
            outlineVariant = Color(0xFF273B2C),
        ),
        light = colaLightScheme(
            primary = Color(0xFF2E7D32),
            primaryContainer = Color(0xFFD0F0D2),
            onPrimaryContainer = Color(0xFF07280B),
            secondary = Color(0xFF388E3C),
            tertiary = Color(0xFF558B2F),
            tintBg = Color(0xFFF7FBF8),
            tintLow = Color(0xFFEEF5F0),
            tintDefault = Color(0xFFE5EFE7),
            tintHigh = Color(0xFFDCE8DF),
            tintHighest = Color(0xFFD0E0D4),
        ),
        backdropTop = Color(0xFF0F2114),
    ),
    SunsetOrange(
        displayName = "日落橘",
        dark = colaDarkScheme(
            primary = Color(0xFFFF9800),
            onPrimary = Color(0xFF2D1600),
            primaryContainer = Color(0xFF8C3200),
            onPrimaryContainer = Color(0xFFFFE0B2),
            secondary = Color(0xFFFFCA28),
            tertiary = Color(0xFFFFB74D),
            background = Color(0xFF110B06),
            surface = Color(0xFF1A130C),
            surfaceLow = Color(0xFF201810),
            surfaceDefault = Color(0xFF291F15),
            surfaceHigh = Color(0xFF34281C),
            surfaceHighest = Color(0xFF403224),
            surfaceVariant = Color(0xFF2A2118),
            outline = Color(0xFF6B5847),
            outlineVariant = Color(0xFF3D3024),
        ),
        light = colaLightScheme(
            primary = Color(0xFFD84E00),
            primaryContainer = Color(0xFFFFDFC7),
            onPrimaryContainer = Color(0xFF3A1200),
            secondary = Color(0xFFE68A00),
            tertiary = Color(0xFFBF6000),
            tintBg = Color(0xFFFCF9F6),
            tintLow = Color(0xFFF6F0EA),
            tintDefault = Color(0xFFF0E7DF),
            tintHigh = Color(0xFFE8DDD4),
            tintHighest = Color(0xFFDFD2C7),
        ),
        backdropTop = Color(0xFF26170A),
    ),
    PlumPurple(
        displayName = "梅子紫",
        dark = colaDarkScheme(
            primary = Color(0xFFC074D0),
            onPrimary = Color(0xFF2B0635),
            primaryContainer = Color(0xFF531B66),
            onPrimaryContainer = Color(0xFFF0D9F7),
            secondary = Color(0xFFCE93D8),
            tertiary = Color(0xFFE1BEE7),
            background = Color(0xFF0D0812),
            surface = Color(0xFF16101E),
            surfaceLow = Color(0xFF1C1426),
            surfaceDefault = Color(0xFF241B30),
            surfaceHigh = Color(0xFF2D223C),
            surfaceHighest = Color(0xFF382B4A),
            surfaceVariant = Color(0xFF261D30),
            outline = Color(0xFF625275),
            outlineVariant = Color(0xFF382C47),
        ),
        light = colaLightScheme(
            primary = Color(0xFF7B1FA2),
            primaryContainer = Color(0xFFF3D8FB),
            onPrimaryContainer = Color(0xFF2C003D),
            secondary = Color(0xFF8E24AA),
            tertiary = Color(0xFFAB47BC),
            tintBg = Color(0xFFFAF8FC),
            tintLow = Color(0xFFF3EEF7),
            tintDefault = Color(0xFFECE5F2),
            tintHigh = Color(0xFFE4DBEC),
            tintHighest = Color(0xFFDBCFE5),
        ),
        backdropTop = Color(0xFF1C102B),
    ),
    MidnightMono(
        displayName = "午夜黑",
        dark = colaDarkScheme(
            primary = Color(0xFFEAEAEA),
            onPrimary = Color(0xFF0E0E0E),
            primaryContainer = Color(0xFF2E2E32),
            onPrimaryContainer = Color(0xFFF5F5F5),
            secondary = Color(0xFFBDBDBD),
            tertiary = Color(0xFF9E9E9E),
            background = Color(0xFF000000),
            surface = Color(0xFF0C0C0E),
            surfaceLow = Color(0xFF131316),
            surfaceDefault = Color(0xFF1A1A1E),
            surfaceHigh = Color(0xFF232328),
            surfaceHighest = Color(0xFF2E2E34),
            surfaceVariant = Color(0xFF1C1C20),
            outline = Color(0xFF54545C),
            outlineVariant = Color(0xFF2B2B30),
        ),
        light = colaLightScheme(
            primary = Color(0xFF18181B),
            primaryContainer = Color(0xFFE4E4E7),
            onPrimaryContainer = Color(0xFF09090B),
            secondary = Color(0xFF3F3F46),
            tertiary = Color(0xFF52525B),
        ),
        backdropTop = Color(0xFF0E0E10),
    ),
    DynamicYou(
        displayName = "Material You (动态取色)",
        dark = colaDarkScheme(
            primary = Color(0xFFEA3E4C),
            primaryContainer = Color(0xFF6A101B),
            onPrimaryContainer = Color(0xFFFFDAD9),
            secondary = Color(0xFFFFB86C),
            tertiary = Color(0xFFFFC7CE),
            background = Color(0xFF0A0A0D),
            surface = Color(0xFF111116),
            surfaceLow = Color(0xFF15151B),
            surfaceDefault = Color(0xFF1B1B22),
            surfaceHigh = Color(0xFF23232C),
            surfaceHighest = Color(0xFF2D2D38),
            surfaceVariant = Color(0xFF222026),
            outline = Color(0xFF55535E),
            outlineVariant = Color(0xFF2F2D36),
        ),
        light = colaLightScheme(
            primary = Color(0xFFD92B3A),
            primaryContainer = Color(0xFFFFDADD),
            onPrimaryContainer = Color(0xFF410008),
            secondary = Color(0xFFE07A2F),
            tertiary = Color(0xFFC25E6D),
        ),
        backdropTop = Color(0xFF220D13),
    ),
}

val ColaTypography = Typography(
    headlineLarge = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.5).sp,
    ),
    headlineMedium = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.3).sp,
    ),
    headlineSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 21.sp,
        lineHeight = 27.sp,
        letterSpacing = (-0.2).sp,
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 19.sp,
        lineHeight = 25.sp,
        letterSpacing = (-0.1).sp,
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    titleSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodyLarge = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 18.sp,
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.2.sp,
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.3.sp,
    ),
)

val LocalPalette = staticCompositionLocalOf { ColaPalette.ColaRed }

@Composable
fun ColaTheme(
    palette: ColaPalette,
    appearanceMode: AppearanceMode = AppearanceMode.System,
    content: @Composable () -> Unit,
) {
    val useDarkTheme = when (appearanceMode) {
        AppearanceMode.System -> isSystemInDarkTheme()
        AppearanceMode.Dark -> true
        AppearanceMode.Light -> false
    }
    val context = LocalContext.current
    val scheme = when {
        palette == ColaPalette.DynamicYou && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (useDarkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        useDarkTheme -> palette.dark
        else -> palette.light
    }
    CompositionLocalProvider(LocalPalette provides palette) {
        MaterialTheme(
            colorScheme = scheme,
            typography = ColaTypography,
            content = content,
        )
    }
}
