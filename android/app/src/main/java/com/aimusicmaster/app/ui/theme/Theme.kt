package com.aimusicmaster.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val Black = Color(0xFF07070B)
val Surface1 = Color(0xFF111118)
val Surface2 = Color(0xFF1A1A24)
val Gold = Color(0xFFD4AF37)
val GoldLight = Color(0xFFF5D67B)
val Purple = Color(0xFF7C3AED)
val PurpleLight = Color(0xFFA78BFA)
val ElectricBlue = Color(0xFF3B82F6)
val Cyan = Color(0xFF22D3EE)
val TextMain = Color(0xFFF4F4F7)
val TextDim = Color(0xFFA1A1B5)
val ErrorRed = Color(0xFFF87171)

val GoldGradient = Brush.linearGradient(listOf(GoldLight, Gold, Color(0xFFB8860B)))
val PremiumGradient = Brush.linearGradient(listOf(Purple, ElectricBlue))
val HeroGradient = Brush.verticalGradient(listOf(Color(0xFF1B1033), Black))

private val scheme = darkColorScheme(
    primary = Gold,
    onPrimary = Black,
    primaryContainer = Color(0xFF3A2E0B),
    onPrimaryContainer = GoldLight,
    secondary = Purple,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFF2E1A5C),
    onSecondaryContainer = PurpleLight,
    tertiary = ElectricBlue,
    onTertiary = Color.White,
    background = Black,
    onBackground = TextMain,
    surface = Surface1,
    onSurface = TextMain,
    surfaceVariant = Surface2,
    onSurfaceVariant = TextDim,
    surfaceContainer = Surface1,
    surfaceContainerHigh = Surface2,
    surfaceContainerHighest = Color(0xFF242432),
    outline = Color(0xFF3A3A4D),
    outlineVariant = Color(0xFF2A2A38),
    error = ErrorRed,
)

private val base = Typography()
private val typography = Typography(
    headlineLarge = base.headlineLarge.copy(fontWeight = FontWeight.Bold),
    headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.Bold),
    titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold),
    titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    labelLarge = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
)

@Composable
fun AIMusicTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, typography = typography, content = content)
}
