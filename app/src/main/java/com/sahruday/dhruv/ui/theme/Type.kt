package com.sahruday.dhruv.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.sahruday.dhruv.R

/** Bundled variable fonts (res/font, SIL OFL 1.1; licenses in assets/licenses). */
@OptIn(ExperimentalTextApi::class)
private fun variable(res: Int, weight: Int) =
    Font(res, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))

val SpaceGrotesk = FontFamily(
    variable(R.font.space_grotesk, 500),
    variable(R.font.space_grotesk, 700),
)

val Inter = FontFamily(
    variable(R.font.inter, 400),
    variable(R.font.inter, 500),
    variable(R.font.inter, 600),
    variable(R.font.inter, 700),
)

private fun display(size: Int, line: Int = size + 6) =
    TextStyle(fontFamily = SpaceGrotesk, fontWeight = FontWeight.Bold, fontSize = size.sp, lineHeight = line.sp)

private fun body(size: Int, weight: FontWeight = FontWeight.Normal, line: Int = size + 6) =
    TextStyle(fontFamily = Inter, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp)

val DhruvTypography = Typography(
    displayLarge = display(84, 88),
    displayMedium = display(52, 58),
    displaySmall = display(36, 42),
    headlineLarge = display(30, 36),
    headlineMedium = display(28, 34),
    headlineSmall = display(22, 28),
    titleLarge = display(20, 26),
    titleMedium = body(15, FontWeight.Medium, 21),
    titleSmall = body(14, FontWeight.SemiBold, 20),
    bodyLarge = body(16, line = 24),
    bodyMedium = body(15, line = 22),
    bodySmall = body(13, line = 18),
    labelLarge = body(15, FontWeight.SemiBold, 20),
    labelMedium = body(12, FontWeight.Medium, 16),
    labelSmall = body(11, FontWeight.Medium, 14),
)

/** "DHRUV" wordmark. */
fun wordmark(size: Int, spacing: Int) =
    TextStyle(fontFamily = SpaceGrotesk, fontWeight = FontWeight.Bold, fontSize = size.sp, letterSpacing = spacing.sp)
