package ing.plexus.vpn.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import ing.plexus.design.PlexusColorSchemes
import ing.plexus.design.PlexusSemanticColors

private val LocalPlexusSemanticColors = compositionLocalOf { PlexusColorSchemes.Dark }

@Composable
fun PlexusVpnTheme(
    themeMode: PlexusThemeMode = PlexusThemeMode.System,
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val darkTheme = when (themeMode) {
        PlexusThemeMode.System -> systemDark
        PlexusThemeMode.Light -> false
        PlexusThemeMode.Dark -> true
    }
    val semantic = if (darkTheme) PlexusColorSchemes.Dark else PlexusColorSchemes.Light
    val materialColors = if (darkTheme) {
        darkColorScheme(
            primary = semantic.accentPrimary,
            onPrimary = semantic.accentPrimaryText,
            background = semantic.background,
            onBackground = semantic.textPrimary,
            surface = semantic.surface,
            onSurface = semantic.textPrimary,
            surfaceVariant = semantic.surfaceRaised,
            onSurfaceVariant = semantic.textMuted,
            outline = semantic.borderStrong,
            error = semantic.error,
        )
    } else {
        lightColorScheme(
            primary = semantic.accentPrimary,
            onPrimary = semantic.accentPrimaryText,
            background = semantic.background,
            onBackground = semantic.textPrimary,
            surface = semantic.surface,
            onSurface = semantic.textPrimary,
            surfaceVariant = semantic.surfaceRaised,
            onSurfaceVariant = semantic.textMuted,
            outline = semantic.borderStrong,
            error = semantic.error,
        )
    }
    CompositionLocalProvider(LocalPlexusSemanticColors provides semantic) {
        MaterialTheme(colorScheme = materialColors, content = content)
    }
}

@Composable
fun plexusSemanticColors(): PlexusSemanticColors = LocalPlexusSemanticColors.current
