package com.arwora.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.sp

@Suppress("DEPRECATION")
private val ArworaPlatformTextStyle = PlatformTextStyle(includeFontPadding = false)

private val ArworaLineHeightStyle = LineHeightStyle(
    alignment = LineHeightStyle.Alignment.Center,
    trim = LineHeightStyle.Trim.None
)

private fun arworaTextStyle(
    fontWeight: FontWeight,
    fontSize: androidx.compose.ui.unit.TextUnit,
    lineHeight: androidx.compose.ui.unit.TextUnit,
    letterSpacing: androidx.compose.ui.unit.TextUnit = 0.sp
): TextStyle = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = fontWeight,
    fontSize = fontSize,
    lineHeight = lineHeight,
    letterSpacing = letterSpacing,
    platformStyle = ArworaPlatformTextStyle,
    lineHeightStyle = ArworaLineHeightStyle
)

val Typography = Typography(
    displaySmall = arworaTextStyle(FontWeight.ExtraBold, 36.sp, 42.sp, (-0.5).sp),
    headlineLarge = arworaTextStyle(FontWeight.Bold, 32.sp, 40.sp, (-0.25).sp),
    headlineMedium = arworaTextStyle(FontWeight.Bold, 26.sp, 32.sp, 0.sp),
    headlineSmall = arworaTextStyle(FontWeight.Bold, 22.sp, 28.sp, 0.sp),
    titleLarge = arworaTextStyle(FontWeight.SemiBold, 22.sp, 28.sp, 0.sp),
    titleMedium = arworaTextStyle(FontWeight.SemiBold, 17.sp, 23.sp, 0.15.sp),
    titleSmall = arworaTextStyle(FontWeight.SemiBold, 14.sp, 20.sp, 0.1.sp),
    bodyLarge = arworaTextStyle(FontWeight.Normal, 16.sp, 24.sp, 0.25.sp),
    bodyMedium = arworaTextStyle(FontWeight.Normal, 14.sp, 20.sp, 0.2.sp),
    bodySmall = arworaTextStyle(FontWeight.Normal, 12.sp, 17.sp, 0.25.sp),
    labelLarge = arworaTextStyle(FontWeight.SemiBold, 14.sp, 20.sp, 0.1.sp),
    labelMedium = arworaTextStyle(FontWeight.Medium, 12.sp, 16.sp, 0.4.sp),
    labelSmall = arworaTextStyle(FontWeight.Medium, 11.sp, 15.sp, 0.4.sp)
)
