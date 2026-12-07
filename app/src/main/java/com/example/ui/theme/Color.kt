package com.example.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import com.example.data.prefs.AccentPalette

// Semantic finance tokens
val IncomeEmeraldDark = Color(0xFF4ADE80)
val IncomeEmeraldLight = Color(0xFF15803D)
val ExpenseCoralDark = Color(0xFFF87171)
val ExpenseCoralLight = Color(0xFFDC2626)
val WarningAmberDark = Color(0xFFFBBF24)
val WarningAmberLight = Color(0xFFD97706)

// Curated FOSS Palettes
private val SageDark = darkColorScheme(
    primary = Color(0xFF4ADE80),
    onPrimary = Color(0xFF052E16),
    primaryContainer = Color(0xFF14532D),
    onPrimaryContainer = Color(0xFFBBF7D0),
    secondary = Color(0xFF86EFAC),
    onSecondary = Color(0xFF06371B),
    secondaryContainer = Color(0xFF1E3A2B),
    onSecondaryContainer = Color(0xFFD1FAE5),
    tertiary = Color(0xFF38BDF8),
    onTertiary = Color(0xFF082F49),
    background = Color(0xFF0E1311),
    onBackground = Color(0xFFE6EFEA),
    surface = Color(0xFF0E1311),
    onSurface = Color(0xFFE6EFEA),
    surfaceVariant = Color(0xFF1A231F),
    onSurfaceVariant = Color(0xFF9FB2A8),
    surfaceContainerLowest = Color(0xFF090D0B),
    surfaceContainerLow = Color(0xFF131A17),
    surfaceContainer = Color(0xFF18211D),
    surfaceContainerHigh = Color(0xFF202B26),
    surfaceContainerHighest = Color(0xFF293630),
    outline = Color(0xFF364840),
    outlineVariant = Color(0xFF23302A),
    error = Color(0xFFF87171),
    onError = Color(0xFF450A0A)
)

private val SageLight = lightColorScheme(
    primary = Color(0xFF15803D),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCFCE7),
    onPrimaryContainer = Color(0xFF052E16),
    secondary = Color(0xFF0F766E),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCCFBF1),
    onSecondaryContainer = Color(0xFF134E4A),
    tertiary = Color(0xFF0284C7),
    onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFFF6FAF7),
    onBackground = Color(0xFF111B15),
    surface = Color(0xFFF6FAF7),
    onSurface = Color(0xFF111B15),
    surfaceVariant = Color(0xFFE5EFE8),
    onSurfaceVariant = Color(0xFF44594C),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF0F6F2),
    surfaceContainer = Color(0xFFEAF2EC),
    surfaceContainerHigh = Color(0xFFE2ECE5),
    surfaceContainerHighest = Color(0xFFD9E6DD),
    outline = Color(0xFF7B9484),
    outlineVariant = Color(0xFFC9DAD0),
    error = Color(0xFFDC2626),
    onError = Color(0xFFFFFFFF)
)

private val SlateDark = darkColorScheme(
    primary = Color(0xFF60A5FA),
    onPrimary = Color(0xFF0B1F3A),
    primaryContainer = Color(0xFF1E3A5F),
    onPrimaryContainer = Color(0xFFDBEAFE),
    secondary = Color(0xFF93C5FD),
    onSecondary = Color(0xFF0B2545),
    secondaryContainer = Color(0xFF1C2C42),
    onSecondaryContainer = Color(0xFFDBEAFE),
    tertiary = Color(0xFF4ADE80),
    background = Color(0xFF0D1117),
    onBackground = Color(0xFFE6EDF3),
    surface = Color(0xFF0D1117),
    onSurface = Color(0xFFE6EDF3),
    surfaceVariant = Color(0xFF161E2B),
    onSurfaceVariant = Color(0xFF94A3B8),
    surfaceContainerLow = Color(0xFF121822),
    surfaceContainer = Color(0xFF17202D),
    surfaceContainerHigh = Color(0xFF1F2A3A),
    surfaceContainerHighest = Color(0xFF283548),
    outline = Color(0xFF334155),
    outlineVariant = Color(0xFF1E293B),
    error = Color(0xFFF87171)
)

private val SlateLight = lightColorScheme(
    primary = Color(0xFF1D4ED8),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDBEAFE),
    onPrimaryContainer = Color(0xFF1E3A8A),
    secondary = Color(0xFF0F766E),
    background = Color(0xFFF8FAFC),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFF8FAFC),
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE2E8F0),
    onSurfaceVariant = Color(0xFF475569),
    surfaceContainerLow = Color(0xFFF1F5F9),
    surfaceContainer = Color(0xFFE8EEF5),
    surfaceContainerHigh = Color(0xFFE2E8F0),
    outline = Color(0xFF64748B),
    outlineVariant = Color(0xFFCBD5E1),
    error = Color(0xFFDC2626)
)

private val AmberDark = darkColorScheme(
    primary = Color(0xFFFBBF24),
    onPrimary = Color(0xFF311B00),
    primaryContainer = Color(0xFF5A3700),
    onPrimaryContainer = Color(0xFFFEF3C7),
    secondary = Color(0xFFFCD34D),
    secondaryContainer = Color(0xFF332613),
    onSecondaryContainer = Color(0xFFFEF3C7),
    tertiary = Color(0xFF34D399),
    background = Color(0xFF12100E),
    onBackground = Color(0xFFF4EFE8),
    surface = Color(0xFF12100E),
    onSurface = Color(0xFFF4EFE8),
    surfaceVariant = Color(0xFF211C16),
    onSurfaceVariant = Color(0xFFB5A999),
    surfaceContainerLow = Color(0xFF181512),
    surfaceContainer = Color(0xFF1F1B17),
    surfaceContainerHigh = Color(0xFF29231E),
    surfaceContainerHighest = Color(0xFF332C25),
    outline = Color(0xFF4A3F35),
    outlineVariant = Color(0xFF2D2620),
    error = Color(0xFFF87171)
)

private val AmberLight = lightColorScheme(
    primary = Color(0xFFB45309),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFEF3C7),
    onPrimaryContainer = Color(0xFF451A03),
    secondary = Color(0xFF15803D),
    background = Color(0xFFFCFBF8),
    onBackground = Color(0xFF1C1917),
    surface = Color(0xFFFCFBF8),
    onSurface = Color(0xFF1C1917),
    surfaceVariant = Color(0xFFF0EAE1),
    onSurfaceVariant = Color(0xFF57534E),
    surfaceContainerLow = Color(0xFFF6F2EC),
    surfaceContainer = Color(0xFFEFE9E0),
    surfaceContainerHigh = Color(0xFFE7DFD3),
    outline = Color(0xFF78716C),
    outlineVariant = Color(0xFFD6CEC2),
    error = Color(0xFFDC2626)
)

private val CoralDark = darkColorScheme(
    primary = Color(0xFFFB7185),
    onPrimary = Color(0xFF3F0614),
    primaryContainer = Color(0xFF6B1228),
    onPrimaryContainer = Color(0xFFFFE4E6),
    secondary = Color(0xFF5EEAD4),
    secondaryContainer = Color(0xFF173130),
    onSecondaryContainer = Color(0xFFCCFBF1),
    tertiary = Color(0xFFFBBF24),
    background = Color(0xFF130F12),
    onBackground = Color(0xFFF3EBEF),
    surface = Color(0xFF130F12),
    onSurface = Color(0xFFF3EBEF),
    surfaceVariant = Color(0xFF221A20),
    onSurfaceVariant = Color(0xFFB6A4AF),
    surfaceContainerLow = Color(0xFF191418),
    surfaceContainer = Color(0xFF201A1F),
    surfaceContainerHigh = Color(0xFF2B2229),
    surfaceContainerHighest = Color(0xFF362A33),
    outline = Color(0xFF4A3B46),
    outlineVariant = Color(0xFF2F242D),
    error = Color(0xFFFCA5A5)
)

private val CoralLight = lightColorScheme(
    primary = Color(0xFFBE123C),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFE4E6),
    onPrimaryContainer = Color(0xFF4C0519),
    secondary = Color(0xFF0F766E),
    background = Color(0xFFFDF8F9),
    onBackground = Color(0xFF1F1418),
    surface = Color(0xFFFDF8F9),
    onSurface = Color(0xFF1F1418),
    surfaceVariant = Color(0xFFF3E5E8),
    onSurfaceVariant = Color(0xFF5C454C),
    surfaceContainerLow = Color(0xFFF8EEF0),
    surfaceContainer = Color(0xFFF1E4E7),
    surfaceContainerHigh = Color(0xFFEAD9DD),
    outline = Color(0xFF836870),
    outlineVariant = Color(0xFFDCC8CD),
    error = Color(0xFFDC2626)
)

fun paletteColorScheme(palette: AccentPalette, darkTheme: Boolean): ColorScheme = when (palette) {
    AccentPalette.SAGE -> if (darkTheme) SageDark else SageLight
    AccentPalette.SLATE -> if (darkTheme) SlateDark else SlateLight
    AccentPalette.AMBER -> if (darkTheme) AmberDark else AmberLight
    AccentPalette.CORAL -> if (darkTheme) CoralDark else CoralLight
}

fun ColorScheme.withAmoledBlack(): ColorScheme = copy(
    background = Color(0xFF000000),
    surface = Color(0xFF000000),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF090B0A),
    surfaceContainer = Color(0xFF101312),
    surfaceContainerHigh = Color(0xFF171B19),
    surfaceContainerHighest = Color(0xFF1E2422),
    surfaceVariant = Color(0xFF121615)
)
