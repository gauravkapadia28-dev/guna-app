package app.guna.tracker.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// Calm, desaturated, colour-blind-safe earth tones meeting WCAG AA (>= 4.5:1) contrast.
private val LightColors = lightColorScheme(
    primary = Color(0xFF475C41),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD6E3CF),
    onPrimaryContainer = Color(0xFF172414),
    secondary = Color(0xFF6B593F),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFEBE1D1),
    onSecondaryContainer = Color(0xFF251D10),
    tertiary = Color(0xFF5D5366),
    onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFFFAF8F4),
    onBackground = Color(0xFF1E1F1C),
    surface = Color(0xFFFAF8F4),
    onSurface = Color(0xFF1E1F1C),
    surfaceVariant = Color(0xFFECE8E0),
    onSurfaceVariant = Color(0xFF4A4842),
    outline = Color(0xFF7B786F),
    outlineVariant = Color(0xFFCFCAC0),
    error = Color(0xFF8C3B32),
    onError = Color(0xFFFFFFFF),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFA9BE9E),
    onPrimary = Color(0xFF1C2918),
    primaryContainer = Color(0xFF31422C),
    onPrimaryContainer = Color(0xFFD6E3CF),
    secondary = Color(0xFFCDB99C),
    onSecondary = Color(0xFF2C2214),
    secondaryContainer = Color(0xFF4A3D29),
    onSecondaryContainer = Color(0xFFEBE1D1),
    tertiary = Color(0xFFBFB3C9),
    onTertiary = Color(0xFF282030),
    background = Color(0xFF141512),
    onBackground = Color(0xFFE7E4DC),
    surface = Color(0xFF141512),
    onSurface = Color(0xFFE7E4DC),
    surfaceVariant = Color(0xFF242520),
    onSurfaceVariant = Color(0xFFC2BEB5),
    outline = Color(0xFF8C887E),
    outlineVariant = Color(0xFF3E3D37),
    error = Color(0xFFE09A91),
    onError = Color(0xFF3C1410),
)

// Pure black OLED mode (`I12`): #000000 background and surface, muted dark cards.
private val BlackColors = DarkColors.copy(
    background = Color(0xFF000000),
    surface = Color(0xFF000000),
    surfaceVariant = Color(0xFF121310),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF0A0B09),
    surfaceContainer = Color(0xFF11120F),
    surfaceContainerHigh = Color(0xFF181916),
    surfaceContainerHighest = Color(0xFF20211D),
)

// Slightly stronger headings for a quiet journal hierarchy without heavier body text.
private val GunaTypography = Typography().let { base ->
    base.copy(
        headlineSmall = base.headlineSmall.copy(
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.2).sp,
        ),
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        titleSmall = base.titleSmall.copy(fontWeight = FontWeight.SemiBold),
    )
}

@Composable
fun GunaTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val systemDark = isSystemInDarkTheme()
    val colors = when (mode) {
        ThemeMode.SYSTEM -> if (systemDark) DarkColors else LightColors
        ThemeMode.LIGHT -> LightColors
        ThemeMode.DARK -> DarkColors
        ThemeMode.BLACK -> BlackColors
    }
    MaterialTheme(colorScheme = colors, typography = GunaTypography, content = content)
}
