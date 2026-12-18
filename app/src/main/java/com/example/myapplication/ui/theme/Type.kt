package com.example.myapplication.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

object NumericTextStyles {
    val Body = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontFeatureSettings = "tnum")
    val Hero = Body.copy(fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.02).em)
    val Section = Body.copy(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
    val Amount = Body.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
    val Label = Body.copy(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
    val Meta = Body.copy(fontSize = 12.sp, lineHeight = 16.sp)
    val Micro = Body.copy(fontSize = 11.5.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium)
}

internal val LedgerTypography = Typography(
    headlineSmall = NumericTextStyles.Hero,
    titleLarge = NumericTextStyles.Section,
    titleMedium = NumericTextStyles.Amount,
    titleSmall = NumericTextStyles.Label.copy(fontWeight = FontWeight.SemiBold),
    bodyMedium = NumericTextStyles.Body,
    bodySmall = NumericTextStyles.Meta,
    labelLarge = NumericTextStyles.Label,
    labelMedium = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
    labelSmall = NumericTextStyles.Micro
)
