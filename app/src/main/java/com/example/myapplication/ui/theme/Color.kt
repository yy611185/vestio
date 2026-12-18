package com.example.myapplication.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// Style B: Swiss Editorial Bento Grid (Warm Paper-Gray Light / Warm Matte Graphite Dark)
internal val WealthLightColorScheme = lightColorScheme(
    primary = Color(0xFF141413),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFEAEAE4),
    onPrimaryContainer = Color(0xFF141413),
    secondary = Color(0xFF1668FF),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFEEF4FF),
    onSecondaryContainer = Color(0xFF1565F6),
    tertiary = Color(0xFF5E5E58),
    background = Color(0xFFF5F5F2),
    onBackground = Color(0xFF141413),
    surface = Color.White,
    onSurface = Color(0xFF141413),
    surfaceVariant = Color(0xFFEAEAE4),
    onSurfaceVariant = Color(0xFF5E5E58),
    surfaceTint = Color.Transparent,
    surfaceContainerLow = Color(0xFFF5F5F2),
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFF7F8FA),
    surfaceContainerHighest = Color(0xFFEAEAE4),
    outline = Color(0xFF8E8E87),
    outlineVariant = Color(0xFFE5E5DF),
    error = Color(0xFFC5221F),
    onError = Color.White
)

internal val WealthDarkColorScheme = darkColorScheme(
    primary = Color(0xFFF4F4F0),
    onPrimary = Color(0xFF141413),
    primaryContainer = Color(0xFF2E2E2B),
    onPrimaryContainer = Color(0xFFF4F4F0),
    secondary = Color(0xFF60A5FA),
    onSecondary = Color(0xFF0E0E0D),
    secondaryContainer = Color(0xFF172336),
    onSecondaryContainer = Color(0xFF60A5FA),
    tertiary = Color(0xFF9A9A92),
    background = Color(0xFF0E0E0D),
    onBackground = Color(0xFFF4F4F0),
    surface = Color(0xFF171716),
    onSurface = Color(0xFFF4F4F0),
    surfaceVariant = Color(0xFF1F1F1D),
    onSurfaceVariant = Color(0xFF9A9A92),
    surfaceTint = Color.Transparent,
    surfaceContainerLow = Color(0xFF1F1F1D),
    surfaceContainer = Color(0xFF171716),
    surfaceContainerHigh = Color(0xFF2E2E2B),
    surfaceContainerHighest = Color(0xFF282825),
    outline = Color(0xFF6E6E67),
    outlineVariant = Color(0xFF282825),
    error = Color(0xFFF25555),
    onError = Color(0xFF0E0E0D)
)

@Immutable
data class LedgerExtendedColors(
    val pnlPositive: Color,
    val pnlNegative: Color,
    val pnlPositiveBg: Color,
    val pnlNegativeBg: Color,
    val success: Color,
    val successBg: Color,
    val danger: Color,
    val dangerBg: Color,
    val warn: Color,
    val warnBg: Color,
    val info: Color,
    val infoBg: Color,
    val heroDivider: Color,
    val muted: Color,
    val primaryHover: Color,
    val track: Color,
    val thumb: Color,
    val scrim: Color,
    val handle: Color,
    val monoUsBg: Color,
    val monoUsInk: Color,
    val monoHkBg: Color,
    val monoHkInk: Color,
    val monoQdBg: Color,
    val monoQdInk: Color,
    val monoFundBg: Color,
    val monoFundInk: Color,
    val monoMmfBg: Color,
    val monoMmfInk: Color,
    val cashDot: Color = Color(0xFF8A93A3),
    val warnStripe: Color = Color(0xFFF59E0B),
    val hkStock: Color = Color(0xFF0E7490),
    val usStock: Color = Color(0xFF3B82F6),
    val fund: Color = Color(0xFFF59E0B),
    val qdii: Color = Color(0xFF8B5CF6),
    val money: Color = Color(0xFF10B981)
)

internal fun ledgerColors(dark: Boolean, redUp: Boolean): LedgerExtendedColors {
    val red = if (dark) Color(0xFFF25555) else Color(0xFFC5221F)
    val green = if (dark) Color(0xFF18C389) else Color(0xFF007A51)
    val colors = LedgerExtendedColors(
        pnlPositive = red,
        pnlNegative = green,
        pnlPositiveBg = if (dark) Color(0xFF2B181A) else Color(0xFFFCE8E6),
        pnlNegativeBg = if (dark) Color(0xFF132920) else Color(0xFFECFDF5),
        success = green,
        successBg = if (dark) Color(0xFF132920) else Color(0xFFECFDF5),
        danger = red,
        dangerBg = if (dark) Color(0xFF2B181A) else Color(0xFFFCE8E6),
        warn = if (dark) Color(0xFFFBBF24) else Color(0xFFB45309),
        warnBg = if (dark) Color(0xFF2B2312) else Color(0xFFFFFBEB),
        info = if (dark) Color(0xFF60A5FA) else Color(0xFF1565F6),
        infoBg = if (dark) Color(0xFF172336) else Color(0xFFEEF4FF),
        heroDivider = if (dark) Color(0xFF22221F) else Color(0xFFEEEEEA),
        muted = if (dark) Color(0xFF8E8E86) else Color(0xFF5E5E58),
        primaryHover = if (dark) Color(0xFFDCDCD6) else Color(0xFF262624),
        track = if (dark) Color(0xFF1F1F1D) else Color(0xFFEAEAE4),
        thumb = if (dark) Color(0xFF2E2E2B) else Color.White,
        scrim = if (dark) Color(0x99000000) else Color(0x5C141413),
        handle = if (dark) Color(0xFF3A3A36) else Color(0xFFD8D8D2),
        monoUsBg = if (dark) Color(0xFF1A2538) else Color(0xFFEFF6FF),
        monoUsInk = if (dark) Color(0xFF60A5FA) else Color(0xFF1D4ED8),
        monoHkBg = if (dark) Color(0xFF13292E) else Color(0xFFECFEFF),
        monoHkInk = if (dark) Color(0xFF22D3EE) else Color(0xFF0E7490),
        monoQdBg = if (dark) Color(0xFF241D36) else Color(0xFFF5F3FF),
        monoQdInk = if (dark) Color(0xFFA78BFA) else Color(0xFF6D28D9),
        monoFundBg = if (dark) Color(0xFF2B2312) else Color(0xFFFFFBEB),
        monoFundInk = if (dark) Color(0xFFFBBF24) else Color(0xFFB45309),
        monoMmfBg = if (dark) Color(0xFF132920) else Color(0xFFECFDF5),
        monoMmfInk = if (dark) Color(0xFF34D399) else Color(0xFF047857)
    )
    return if (redUp) colors else colors.copy(
        pnlPositive = colors.pnlNegative,
        pnlNegative = colors.pnlPositive,
        pnlPositiveBg = colors.pnlNegativeBg,
        pnlNegativeBg = colors.pnlPositiveBg
    )
}

val LocalLedgerColors = staticCompositionLocalOf { ledgerColors(dark = false, redUp = true) }
