package com.example.myapplication.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// 有序的账页：与 web/style.css 的变量一一对应
internal val WealthLightColorScheme = lightColorScheme(
    primary = Color(0xFF22221F),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFEFEFEC),
    onPrimaryContainer = Color(0xFF201F1B),
    secondary = Color(0xFF71552F),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFF5F1E9),
    onSecondaryContainer = Color(0xFF71552F),
    tertiary = Color(0xFF967748),
    background = Color(0xFFF8F8F5),
    onBackground = Color(0xFF201F1B),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF201F1B),
    surfaceVariant = Color(0xFFEFEFEC),
    onSurfaceVariant = Color(0xFF6C6C64),
    surfaceTint = Color.Transparent,
    surfaceContainerLow = Color(0xFFF8F8F5),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFF7F7F4),
    surfaceContainerHighest = Color(0xFFEFEFEC),
    outline = Color(0xFF8E8D84),
    outlineVariant = Color(0xFFE9E8E2),
    error = Color(0xFFB33E2D),
    onError = Color(0xFFFFFFFF)
)

internal val WealthDarkColorScheme = darkColorScheme(
    primary = Color(0xFFF2EEE3),
    onPrimary = Color(0xFF171715),
    primaryContainer = Color(0xFF46463F),
    onPrimaryContainer = Color(0xFFF8F7F1),
    secondary = Color(0xFFE1C393),
    onSecondary = Color(0xFF171715),
    secondaryContainer = Color(0xFF353026),
    onSecondaryContainer = Color(0xFFE1C393),
    tertiary = Color(0xFFD0B17B),
    background = Color(0xFF171715),
    onBackground = Color(0xFFF8F7F1),
    surface = Color(0xFF21211F),
    onSurface = Color(0xFFF8F7F1),
    surfaceVariant = Color(0xFF353530),
    onSurfaceVariant = Color(0xFFABA99F),
    surfaceTint = Color.Transparent,
    surfaceContainerLow = Color(0xFF292925),
    surfaceContainer = Color(0xFF21211F),
    surfaceContainerHigh = Color(0xFF46463F),
    surfaceContainerHighest = Color(0xFF383832),
    outline = Color(0xFF77776D),
    outlineVariant = Color(0xFF383832),
    error = Color(0xFFF0706A),
    onError = Color(0xFF171715)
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
    val red = if (dark) Color(0xFFF0706A) else Color(0xFFB33E2D)
    val redBg = if (dark) Color(0xFF2D1B1E) else Color(0xFFFBEDEC)
    val green = if (dark) Color(0xFF45B98B) else Color(0xFF117358)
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
        info = if (dark) Color(0xFFE1C393) else Color(0xFF71552F),
        infoBg = if (dark) Color(0xFF353026) else Color(0xFFF5F1E9),
        heroDivider = if (dark) Color(0xFF383832) else Color(0xFFE9E8E2),
        muted = if (dark) Color(0xFFABA99F) else Color(0xFF6C6C64),
        primaryHover = if (dark) Color(0xFFDDD7C7) else Color(0xFF414039),
        track = if (dark) Color(0xFF353530) else Color(0xFFEFEFEC),
        thumb = if (dark) Color(0xFF46463F) else Color(0xFFFFFFFF),
        scrim = if (dark) Color(0x99000000) else Color(0x66201F1B),
        handle = if (dark) Color(0xFF55544B) else Color(0xFFDCDAD1),
        monoBg = if (dark) Color(0xFF353530) else Color(0xFFEFEFEC),
        monoInk = if (dark) Color(0xFFCDCBC1) else Color(0xFF53534D),
        dividend = if (dark) Color(0xFF74BACF) else Color(0xFF2A6F86),
        dividendBg = if (dark) Color(0xFF16292F) else Color(0xFFE9F2F5),
        split = if (dark) Color(0xFFB3A5E0) else Color(0xFF5D4E8C),
        splitBg = if (dark) Color(0xFF25213A) else Color(0xFFF0EEF6),
        series = if (dark) listOf(
            Color(0xFFF3EEDF), Color(0xFFCAC5B8), Color(0xFFABA99F), Color(0xFF86857B), Color(0xFF656459), Color(0xFF474740)
        ) else listOf(
            Color(0xFF292926), Color(0xFF50504D), Color(0xFF797975), Color(0xFF9D9D99), Color(0xFFBDBDB9), Color(0xFFD5D3CC)
        )
    )
}

val LocalLedgerColors = staticCompositionLocalOf { ledgerColors(dark = false, redUp = true) }
