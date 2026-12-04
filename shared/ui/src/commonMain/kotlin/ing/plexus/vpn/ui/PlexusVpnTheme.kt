package ing.plexus.vpn.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import ing.plexus.design.PlexusColorSchemes
import ing.plexus.design.PlexusSemanticColors

@Composable
fun PlexusVpnTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val semantic = if (darkTheme) PlexusColorSchemes.Dark else PlexusColorSchemes.Light
    val materialColors = if (darkTheme) {
        darkColorScheme(
            primary = semantic.accentPrimary,
            onPrimary = semantic.accentPrimaryText,
            background = semantic.background,
            onBackground = semantic.textPrimary,
            surface = semantic.surface,
            onSurface = semantic.textPrimary,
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
            error = semantic.error,
        )
    }
    MaterialTheme(colorScheme = materialColors, content = content)
}

@Composable
fun plexusSemanticColors(darkTheme: Boolean = isSystemInDarkTheme()): PlexusSemanticColors =
    if (darkTheme) PlexusColorSchemes.Dark else PlexusColorSchemes.Light
