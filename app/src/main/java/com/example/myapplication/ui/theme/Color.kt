package com.example.myapplication.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// 有序的账页：与 web/style.css 的变量一一对应
internal val WealthLightColorScheme = lightColorScheme(
    primary = Color(0xFF22395B),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE9EDF1),
    onPrimaryContainer = Color(0xFF121A26),
    secondary = Color(0xFF2C5A94),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFEDF1F6),
    onSecondaryContainer = Color(0xFF2C5A94),
    tertiary = Color(0xFF4C5868),
    background = Color(0xFFF3F5F7),
    onBackground = Color(0xFF121A26),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF121A26),
    surfaceVariant = Color(0xFFE9EDF1),
    onSurfaceVariant = Color(0xFF5F6B7B),
    surfaceTint = Color.Transparent,
    surfaceContainerLow = Color(0xFFF3F5F7),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFF7F9FA),
    surfaceContainerHighest = Color(0xFFE9EDF1),
    outline = Color(0xFF8390A0),
    outlineVariant = Color(0xFFE1E6EB),
    error = Color(0xFFBE2F2B),
    onError = Color(0xFFFFFFFF)
)

internal val WealthDarkColorScheme = darkColorScheme(
    primary = Color(0xFFA9C3E6),
    onPrimary = Color(0xFF0C1118),
    primaryContainer = Color(0xFF2A3644),
    onPrimaryContainer = Color(0xFFEDF1F5),
    secondary = Color(0xFFA9C3E6),
    onSecondary = Color(0xFF0C1118),
    secondaryContainer = Color(0xFF1B2736),
    onSecondaryContainer = Color(0xFFA9C3E6),
    tertiary = Color(0xFFAAB5C2),
    background = Color(0xFF0C1118),
    onBackground = Color(0xFFEDF1F5),
    surface = Color(0xFF131A23),
    onSurface = Color(0xFFEDF1F5),
    surfaceVariant = Color(0xFF1D2733),
    onSurfaceVariant = Color(0xFF8793A2),
    surfaceTint = Color.Transparent,
    surfaceContainerLow = Color(0xFF18212B),
    surfaceContainer = Color(0xFF131A23),
    surfaceContainerHigh = Color(0xFF2A3644),
    surfaceContainerHighest = Color(0xFF232D39),
    outline = Color(0xFF5F6D7D),
    outlineVariant = Color(0xFF232D39),
    error = Color(0xFFF0706A),
    onError = Color(0xFF0C1118)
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
    val warnStripe: Color,
    val info: Color,
    val infoBg: Color,
    val heroDivider: Color,
    val muted: Color,
    val primaryHover: Color,
    val track: Color,
    val thumb: Color,
    val scrim: Color,
    val handle: Color,
    val monoBg: Color,
    val monoInk: Color,
    /** 分红与拆股标记，不随涨跌配色变化。 */
    val dividend: Color,
    val dividendBg: Color,
    val split: Color,
    val splitBg: Color,
    /** 资产序列：按占比从大到小取色，由深到浅。 */
    val series: List<Color>
)

internal fun ledgerColors(dark: Boolean, redUp: Boolean): LedgerExtendedColors {
    val red = if (dark) Color(0xFFF0706A) else Color(0xFFBE2F2B)
    val redBg = if (dark) Color(0xFF2D1B1E) else Color(0xFFFBEDEC)
    val green = if (dark) Color(0xFF45B98B) else Color(0xFF16734F)
    val greenBg = if (dark) Color(0xFF142A24) else Color(0xFFEAF4EF)
    return LedgerExtendedColors(
        pnlPositive = if (redUp) red else green,
        pnlNegative = if (redUp) green else red,
        pnlPositiveBg = if (redUp) redBg else greenBg,
        pnlNegativeBg = if (redUp) greenBg else redBg,
        success = green,
        successBg = greenBg,
        danger = red,
        dangerBg = redBg,
        warn = if (dark) Color(0xFFE0A64B) else Color(0xFF96590A),
        warnBg = if (dark) Color(0xFF2A2316) else Color(0xFFFBF4E8),
        warnStripe = if (dark) Color(0xFFE0A64B) else Color(0xFF96590A),
        info = if (dark) Color(0xFFA9C3E6) else Color(0xFF2C5A94),
        infoBg = if (dark) Color(0xFF1B2736) else Color(0xFFEDF1F6),
        heroDivider = if (dark) Color(0xFF232D39) else Color(0xFFE1E6EB),
        muted = if (dark) Color(0xFF8793A2) else Color(0xFF5F6B7B),
        primaryHover = if (dark) Color(0xFFC2D5EF) else Color(0xFF1A2D49),
        track = if (dark) Color(0xFF1D2733) else Color(0xFFE9EDF1),
        thumb = if (dark) Color(0xFF2A3644) else Color(0xFFFFFFFF),
        scrim = if (dark) Color(0x99000000) else Color(0x66121A26),
        handle = if (dark) Color(0xFF465362) else Color(0xFFC3CCD6),
        monoBg = if (dark) Color(0xFF1D2733) else Color(0xFFE9EDF1),
        monoInk = if (dark) Color(0xFFAAB5C2) else Color(0xFF4C5868),
        dividend = if (dark) Color(0xFF74BACF) else Color(0xFF2A6F86),
        dividendBg = if (dark) Color(0xFF16292F) else Color(0xFFE9F2F5),
        split = if (dark) Color(0xFFB3A5E0) else Color(0xFF5D4E8C),
        splitBg = if (dark) Color(0xFF25213A) else Color(0xFFF0EEF6),
        series = if (dark) listOf(
            Color(0xFFA9C3E6), Color(0xFF7C9CC6), Color(0xFF587AA6), Color(0xFF435F82), Color(0xFF34495F), Color(0xFF293645)
        ) else listOf(
            Color(0xFF22395B), Color(0xFF4A6A94), Color(0xFF7F9CBD), Color(0xFFA9BCCB), Color(0xFFC9D3DA), Color(0xFFE0E5E9)
        )
    )
}

val LocalLedgerColors = staticCompositionLocalOf { ledgerColors(dark = false, redUp = true) }
