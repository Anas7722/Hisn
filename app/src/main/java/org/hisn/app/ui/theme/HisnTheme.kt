package org.hisn.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape

/**
 * Official Hisn Brand Palette:
 * - Deep Navy (#1F2D3F): Primary brand surface
 * - Turquoise (#13DCC1): Accent / active shield highlight
 * - Premium Gold (#C6A15B): Luxury & spiritual accent (Purity Score, Fortress badge)
 * - Pure White (#FFFFFF): Crisp primary foreground
 */
object HisnBrandColors {
    val MidnightBackground = Color(0xFF0F1722)
    val DeepNavy = Color(0xFF1F2D3F)
    val DeepNavyElevated = Color(0xFF26384E)
    val CardBorder = Color(0xFF314661)
    val Turquoise = Color(0xFF13DCC1)
    val TurquoiseDim = Color(0x2613DCC1)
    val OnTurquoise = Color(0xFF0A1922)
    val PremiumGold = Color(0xFFC6A15B)
    val PremiumGoldDim = Color(0x26C6A15B)
    val OnGold = Color(0xFF1B150A)
    val PureWhite = Color(0xFFFFFFFF)
    val MutedText = Color(0xFFA9BACF)
    val CalmCoral = Color(0xFFE05A5A)
    val CalmCoralContainer = Color(0xFF2D1B22)
    val CalmCoralBorder = Color(0x66E05A5A)
}

private val HisnDarkColorScheme = darkColorScheme(
    primary = HisnBrandColors.Turquoise,
    onPrimary = HisnBrandColors.OnTurquoise,
    primaryContainer = HisnBrandColors.DeepNavyElevated,
    onPrimaryContainer = HisnBrandColors.PureWhite,
    secondary = HisnBrandColors.PremiumGold,
    onSecondary = HisnBrandColors.OnGold,
    secondaryContainer = HisnBrandColors.PremiumGoldDim,
    onSecondaryContainer = HisnBrandColors.PremiumGold,
    background = HisnBrandColors.MidnightBackground,
    onBackground = HisnBrandColors.PureWhite,
    surface = HisnBrandColors.DeepNavy,
    onSurface = HisnBrandColors.PureWhite,
    surfaceVariant = HisnBrandColors.DeepNavyElevated,
    onSurfaceVariant = HisnBrandColors.MutedText,
    outline = HisnBrandColors.CardBorder,
    error = HisnBrandColors.CalmCoral,
    onError = HisnBrandColors.PureWhite,
    errorContainer = HisnBrandColors.CalmCoralContainer,
    onErrorContainer = HisnBrandColors.PureWhite,
)

private val HisnTypography = Typography(
    displaySmall = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 36.sp,
        lineHeight = 44.sp,
        color = HisnBrandColors.PureWhite,
    ),
    headlineMedium = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 26.sp,
        lineHeight = 34.sp,
        color = HisnBrandColors.PureWhite,
    ),
    headlineSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 21.sp,
        lineHeight = 28.sp,
        color = HisnBrandColors.PureWhite,
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 25.sp,
        color = HisnBrandColors.PureWhite,
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        color = HisnBrandColors.PureWhite,
    ),
    bodyLarge = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
        color = HisnBrandColors.PureWhite,
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        color = HisnBrandColors.MutedText,
    ),
    bodySmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 18.sp,
        color = HisnBrandColors.MutedText,
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
)

private val HisnShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun HisnTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = HisnDarkColorScheme,
        typography = HisnTypography,
        shapes = HisnShapes,
        content = content,
    )
}
