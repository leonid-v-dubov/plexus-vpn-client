package ing.plexus.vpn.auth

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

// Auth screen palette — the dark first-run scene, independent of the app theme.
val BgScreen = Color(0xFF0B0D14)
val BgSurface = Color(0xFF141722)
val BorderSubtle = Color(0x1AFFFFFF)
val TextPrimary = Color(0xFFF3F4F6)
val TextSecondary = Color(0xFF9CA3AF)
val TextMuted = Color(0xFF6B7280)
val Accent = Color(0xFFF59E0B)
val AccentText = Color(0xFF090A0F)
val DisabledBg = Color(0xFF232736)
val ErrorRed = Color(0xFFEF4444)
val PillGreen = Color(0xFF34D399)
val PillDot = Color(0xFF10B981)

/** Dark auth backdrop with the top amber radial glow and the faint grid —
 * the exact scene the sign-in and registration screens share. */
@Composable
fun AuthBackdrop(content: @Composable () -> Unit) {
    Box(modifier = Modifier.fillMaxSize().background(BgScreen)) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(
                Brush.radialGradient(
                    colors = listOf(Color(0x24F59E0B), Color.Transparent),
                    center = Offset(size.width / 2f, 0f),
                    radius = size.height * 0.48f,
                ),
            )
            val step = 36.dp.toPx()
            val line = Color(0x06FFFFFF)
            var x = 0f
            while (x < size.width) {
                drawLine(line, Offset(x, 0f), Offset(x, size.height), 1f)
                x += step
            }
            var y = 0f
            while (y < size.height) {
                drawLine(line, Offset(0f, y), Offset(size.width, y), 1f)
                y += step
            }
        }
        content()
    }
}
