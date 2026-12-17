package com.nuvio.app.core.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import com.nuvio.app.isDesktop

/** Matches the public RoosterTV site palette in apps/site/styles.css. */
internal object RoosterBrandColors {
    val background = Color(0xFF0B0D10)
    val deep = Color(0xFF07080A)
    val panel = Color(0xFF12151A)
    val elevated = Color(0xFF171B21)
    val text = Color(0xFFF5F2ED)
    val muted = Color(0xFF9AA3AD)
    val amber = Color(0xFFFFA51F)
    val ember = Color(0xFFE03A2F)
    val jade = Color(0xFF4FD1A1)
    val line = text.copy(alpha = 0.10f)
    val selection = amber.copy(alpha = 0.15f)
}

private val roosterPalette = with(RoosterBrandColors) {
    ThemeColorPalette(
        secondary = amber,
        secondaryVariant = ember,
        accentGradient = listOf(ember, amber),
        nativeAccentHex = "#FFA51F",
        onSecondary = deep,
        onSecondaryVariant = text,
        focusRing = amber,
        focusBackground = Color(0xFF302417),
        background = background,
        backgroundElevated = elevated,
        backgroundCard = panel,
    )
}

/** Applies the RoosterTV look within desktop screens without replacing the user's app theme. */
@Composable
internal fun RoosterBrandTheme(content: @Composable () -> Unit) {
    if (!isDesktop) {
        content()
        return
    }
    val current = MaterialTheme.nuvio
    val brand = RoosterBrandColors
    val scheme = MaterialTheme.colorScheme.copy(
        primary = brand.amber,
        onPrimary = brand.deep,
        primaryContainer = roosterPalette.focusBackground,
        onPrimaryContainer = brand.text,
        secondary = brand.ember,
        onSecondary = brand.text,
        secondaryContainer = brand.panel,
        onSecondaryContainer = brand.text,
        background = brand.background,
        onBackground = brand.text,
        surface = brand.panel,
        onSurface = brand.text,
        surfaceVariant = brand.elevated,
        onSurfaceVariant = brand.muted,
        surfaceTint = brand.amber,
        surfaceContainerLowest = brand.deep,
        surfaceContainerLow = brand.background,
        surfaceContainer = brand.panel,
        surfaceContainerHigh = brand.elevated,
        surfaceContainerHighest = brand.elevated,
        outline = brand.muted,
        outlineVariant = brand.line,
    )
    val colors = current.colors.copy(
        background = brand.background,
        surface = brand.panel,
        surfaceElevated = brand.elevated,
        surfaceCard = brand.panel,
        surfaceSheet = brand.panel,
        surfaceDialog = brand.elevated,
        surfacePopover = brand.elevated,
        textPrimary = brand.text,
        textSecondary = Color(0xFFBDC4CB),
        textMuted = brand.muted,
        textDisabled = brand.muted.copy(alpha = 0.45f),
        textInverse = brand.deep,
        accent = brand.amber,
        accentStrong = brand.ember,
        onAccent = brand.deep,
        focusRing = brand.amber,
        focusBackground = roosterPalette.focusBackground,
        borderSubtle = brand.line,
        borderDefault = brand.text.copy(alpha = 0.18f),
        borderFocus = brand.amber,
        borderSelected = brand.amber,
        overlaySelected = brand.selection,
        success = brand.jade,
    )
    CompositionLocalProvider(
        LocalNuvioThemeTokens provides current.copy(colors = colors),
        LocalThemePalette provides roosterPalette,
    ) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
