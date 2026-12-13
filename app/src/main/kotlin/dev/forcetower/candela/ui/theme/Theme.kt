package dev.forcetower.candela.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private val Amber = Color(0xFFF5A623)
private val AmberContainer = Color(0xFF5A3D00)
private val Ember = Color(0xFFFFB86B)

private val CandelaDark = darkColorScheme(
    primary = Amber,
    onPrimary = Color(0xFF2B1A00),
    primaryContainer = AmberContainer,
    onPrimaryContainer = Color(0xFFFFDDB0),
    secondary = Ember,
    onSecondary = Color(0xFF3A2100),
    secondaryContainer = Color(0xFF3B2F22),
    onSecondaryContainer = Color(0xFFF6DFC5),
    tertiary = Color(0xFF9FCFB0),
    background = Color(0xFF0E0D0B),
    onBackground = Color(0xFFEDE6DD),
    surface = Color(0xFF0E0D0B),
    onSurface = Color(0xFFEDE6DD),
    surfaceVariant = Color(0xFF2A251F),
    onSurfaceVariant = Color(0xFFCFC5B8),
    surfaceContainerLowest = Color(0xFF090807),
    surfaceContainerLow = Color(0xFF161411),
    surfaceContainer = Color(0xFF1B1915),
    surfaceContainerHigh = Color(0xFF25221D),
    surfaceContainerHighest = Color(0xFF302C26),
    outline = Color(0xFF988F83),
    outlineVariant = Color(0xFF4C463E),
    error = Color(0xFFFFB4AB),
)

private val CandelaTypography = Typography().run {
    copy(
        displaySmall = displaySmall.copy(fontWeight = FontWeight.SemiBold),
        headlineMedium = headlineMedium.copy(fontWeight = FontWeight.SemiBold),
        headlineSmall = headlineSmall.copy(fontWeight = FontWeight.SemiBold),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.SemiBold),
        labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.4.sp),
    )
}

@Composable
fun CandelaTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = CandelaDark, typography = CandelaTypography, content = content)
}
