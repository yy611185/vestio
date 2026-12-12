package com.example.myapplication.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

object NumericTextStyles {
    val Body = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontFeatureSettings = "tnum")
    val Hero = Body.copy(fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.025).em)
    val Amount = Body.copy(fontSize = 18.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold)
    val Meta = Body.copy(fontSize = 12.sp, lineHeight = 18.sp)
}

internal val LedgerTypography = Typography(
    bodyMedium = NumericTextStyles.Body,
    bodySmall = NumericTextStyles.Meta,
    labelLarge = NumericTextStyles.Body.copy(fontWeight = FontWeight.Medium),
    labelMedium = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
    titleMedium = NumericTextStyles.Body.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
)
