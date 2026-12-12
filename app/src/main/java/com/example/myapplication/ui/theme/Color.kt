package com.example.myapplication.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

internal val WealthLightColorScheme = lightColorScheme(
    primary = Color(0xFF111418), onPrimary = Color.White,
    primaryContainer = Color(0xFFEEF3FF), onPrimaryContainer = Color(0xFF1668FF),
    secondaryContainer = Color(0xFFEEF3FF), onSecondaryContainer = Color(0xFF1668FF),
    background = Color(0xFFF5F6F8), surface = Color.White,
    surfaceVariant = Color(0xFFF7F8FA), surfaceContainer = Color.White,
    secondary = Color(0xFF1668FF), surfaceTint = Color.Transparent,
    surfaceContainerHigh = Color(0xFFFFFFFF), surfaceContainerHighest = Color(0xFFF7F8FA),
    surfaceContainerLow = Color(0xFFF7F8FA), outline = Color(0xFF8A93A3),
    outlineVariant = Color(0xFFE8EBF0), onBackground = Color(0xFF111418),
    onSurface = Color(0xFF111418), onSurfaceVariant = Color(0xFF5A6270)
)

internal val WealthDarkColorScheme = darkColorScheme(
    primary = Color(0xFF2F7BFF), onPrimary = Color.White,
    primaryContainer = Color(0xFF17253D), onPrimaryContainer = Color(0xFF60A5FA),
    secondaryContainer = Color(0xFF17253D), onSecondaryContainer = Color(0xFF60A5FA),
    background = Color(0xFF0B0D11), surface = Color(0xFF13161C),
    surfaceVariant = Color(0xFF1A1E26), surfaceContainer = Color(0xFF13161C),
    secondary = Color(0xFF60A5FA), surfaceTint = Color.Transparent,
    surfaceContainerHigh = Color(0xFF13161C), surfaceContainerHighest = Color(0xFF1A1E26),
    surfaceContainerLow = Color(0xFF1A1E26), outline = Color(0xFF697282),
    outlineVariant = Color(0xFF232833), onBackground = Color(0xFFF2F4F8),
    onSurface = Color(0xFFF2F4F8), onSurfaceVariant = Color(0xFF98A1B0)
)

@Immutable
data class LedgerExtendedColors(
    val pnlPositive: Color,
    val pnlNegative: Color,
    val pnlPositiveBg: Color,
    val pnlNegativeBg: Color,
    val warn: Color,
    val warnBg: Color,
    val info: Color,
    val infoBg: Color,
    val heroDivider: Color,
    val muted: Color,
    val primaryHover: Color,
    val warnStripe: Color = Color(0xFFF59E0B),
    val hkStock: Color = Color(0xFF0E7490),
    val usStock: Color = Color(0xFF3B82F6),
    val fund: Color = Color(0xFFF59E0B),
    val qdii: Color = Color(0xFF8B5CF6),
    val money: Color = Color(0xFF10B981)
)

internal fun ledgerColors(dark: Boolean, redUp: Boolean): LedgerExtendedColors {
    val red = if (dark) Color(0xFFF25555) else Color(0xFFE53935)
    val green = if (dark) Color(0xFF18C389) else Color(0xFF00A870)
    val colors = LedgerExtendedColors(
        pnlPositive = red,
        pnlNegative = green,
        pnlPositiveBg = if (dark) red.copy(alpha = .14f) else Color(0xFFFEF2F2),
        pnlNegativeBg = if (dark) green.copy(alpha = .14f) else Color(0xFFECFDF5),
        warn = if (dark) Color(0xFFFBBF24) else Color(0xFFB45309),
        warnBg = if (dark) Color(0xFFF59E0B).copy(alpha = .10f) else Color(0xFFFFFBF2),
        info = if (dark) Color(0xFF60A5FA) else Color(0xFF1668FF),
        infoBg = if (dark) Color(0xFF60A5FA).copy(alpha = .14f) else Color(0xFFEEF3FF),
        heroDivider = if (dark) Color(0xFF202530) else Color(0xFFF0F2F5),
        muted = if (dark) Color(0xFF697282) else Color(0xFF8A93A3),
        primaryHover = if (dark) Color(0xFF3B82F6) else Color(0xFF262B33)
    )
    return if (redUp) colors else colors.copy(
        pnlPositive = colors.pnlNegative, pnlNegative = colors.pnlPositive,
        pnlPositiveBg = colors.pnlNegativeBg, pnlNegativeBg = colors.pnlPositiveBg
    )
}

val LocalLedgerColors = staticCompositionLocalOf { ledgerColors(dark = false, redUp = true) }
