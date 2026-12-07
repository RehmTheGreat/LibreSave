package com.example.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.example.data.prefs.AccentPalette
import com.example.data.prefs.ThemeMode
import com.example.ui.components.LocalIsThemeSwitching
import com.example.ui.components.LocalTooltipGroupState
import com.example.ui.components.TooltipGroupState

private val LibreSaveShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun LibreSaveTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    useDynamicColor: Boolean = true,
    amoledBlack: Boolean = false,
    accentPalette: AccentPalette = AccentPalette.SAGE,
    appFontScale: Float = 1.0f,
    content: @Composable () -> Unit
) {
    val darkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }

    val context = LocalContext.current
    val baseScheme = if (useDynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        paletteColorScheme(accentPalette, darkTheme)
    }

    val finalScheme = if (darkTheme && amoledBlack) baseScheme.withAmoledBlack() else baseScheme

    // Rule 7: Mark 1-frame theme-switching state so animated colors snap instantaneously
    val themeKey = remember(themeMode, useDynamicColor, amoledBlack, accentPalette) {
        "$themeMode|$useDynamicColor|$amoledBlack|$accentPalette"
    }
    var lastThemeKey by remember { mutableStateOf(themeKey) }
    var isSwitching by remember { mutableStateOf(false) }
    if (themeKey != lastThemeKey) {
        lastThemeKey = themeKey
        isSwitching = true
    }
    LaunchedEffect(themeKey) {
        if (isSwitching) {
            kotlinx.coroutines.yield()
            isSwitching = false
        }
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            if (window != null) {
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !darkTheme
                controller.isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }

    val baseDensity = LocalDensity.current
    val scaledDensity = remember(baseDensity, appFontScale) {
        Density(
            density = baseDensity.density,
            fontScale = baseDensity.fontScale * appFontScale.coerceIn(0.85f, 1.35f)
        )
    }
    val tooltipGroupState = remember { TooltipGroupState() }

    CompositionLocalProvider(
        LocalDensity provides scaledDensity,
        LocalIsThemeSwitching provides isSwitching,
        LocalTooltipGroupState provides tooltipGroupState
    ) {
        MaterialTheme(
            colorScheme = finalScheme,
            typography = LibreSaveTypography,
            shapes = LibreSaveShapes,
            content = content
        )
    }
}

