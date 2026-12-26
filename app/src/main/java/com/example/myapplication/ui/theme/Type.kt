package com.example.myapplication.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import com.example.myapplication.R
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

private val VestioRounded = FontFamily(
    Font(R.font.vestio_rounded_regular, FontWeight.Normal),
    Font(R.font.vestio_rounded_medium, FontWeight.Medium)
)

object NumericTextStyles {
    val Body = TextStyle(fontFamily = VestioRounded, fontSynthesis = FontSynthesis.None, fontSize = 14.sp, lineHeight = 20.sp, fontFeatureSettings = "tnum")
    val Hero = Body.copy(fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.015).em)
    val Section = Body.copy(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
    val Amount = Body.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
    val Label = Body.copy(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
    val Meta = Body.copy(fontSize = 12.sp, lineHeight = 16.sp)
    val Micro = Body.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium)
}

internal val LedgerTypography = Typography(
    bodyLarge = NumericTextStyles.Body.copy(fontSize = 16.sp, lineHeight = 24.sp),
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
