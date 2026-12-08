package ing.plexus.vpn.auth

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

// Auth screen palette — the dark first-run scene, independent of the app theme.
// Shared by the sign-in and registration scenes so both read as one product surface.
internal val AuthBgScreen = Color(0xFF0B0D14)
internal val AuthBgSurface = Color(0xFF141722)
internal val AuthBorderSubtle = Color(0x1AFFFFFF)
internal val AuthTextPrimary = Color(0xFFF3F4F6)
internal val AuthTextSecondary = Color(0xFF9CA3AF)
internal val AuthTextMuted = Color(0xFF6B7280)
internal val AuthAccent = Color(0xFFF59E0B)
internal val AuthAccentText = Color(0xFF090A0F)
internal val AuthDisabledBg = Color(0xFF232736)
internal val AuthErrorRed = Color(0xFFEF4444)
internal val AuthPillGreen = Color(0xFF34D399)
internal val AuthPillDot = Color(0xFF10B981)

@Composable
internal fun AuthBackdrop(content: @Composable () -> Unit) {
    Box(modifier = Modifier.fillMaxSize().background(AuthBgScreen)) {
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

@Composable
internal fun authFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = AuthBgSurface,
    unfocusedContainerColor = AuthBgSurface,
    disabledContainerColor = AuthBgSurface,
    focusedBorderColor = AuthAccent,
    unfocusedBorderColor = AuthBorderSubtle,
    focusedTextColor = AuthTextPrimary,
    unfocusedTextColor = AuthTextPrimary,
    focusedLabelColor = AuthAccent,
    unfocusedLabelColor = AuthTextMuted,
    cursorColor = AuthAccent,
)
