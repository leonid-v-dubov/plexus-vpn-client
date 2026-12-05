package ing.plexus.vpn.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import ing.plexus.design.PlexusTypography
import ing.plexus.vpn.core.control.ConnectionPhase

@Composable
fun ConnectButton(
    phase: ConnectionPhase,
    label: String,
    accessibilityLabel: String,
    glyph: Painter,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = plexusSemanticColors()
    val ringColor = when (phase) {
        ConnectionPhase.Connected -> colors.success
        ConnectionPhase.Error -> colors.error
        ConnectionPhase.Degraded -> colors.warning
        ConnectionPhase.Connecting, ConnectionPhase.Reconnecting, ConnectionPhase.Selecting -> colors.accentPrimary
        else -> colors.textMuted
    }
    val glyphAlpha = when (phase) {
        ConnectionPhase.Connected -> 1f
        ConnectionPhase.Connecting, ConnectionPhase.Reconnecting, ConnectionPhase.Selecting -> 0.82f
        else -> 0.68f
    }
    val glyphColorFilter = if (phase == ConnectionPhase.Connected) {
        null
    } else {
        ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })
    }
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(152.dp)
                .clip(CircleShape)
                .clickable(enabled = enabled, onClick = onClick)
                .alpha(if (enabled) 1f else 0.45f)
                .semantics { contentDescription = accessibilityLabel },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.size(152.dp)) {
                drawCircle(
                    color = if (phase == ConnectionPhase.Connected) {
                        colors.success.copy(alpha = 0.10f)
                    } else {
                        colors.surfaceRaised.copy(alpha = 0.38f)
                    },
                )
                drawCircle(
                    color = ringColor,
                    style = Stroke(width = 4.dp.toPx()),
                )
            }
            if (phase == ConnectionPhase.Connecting || phase == ConnectionPhase.Reconnecting || phase == ConnectionPhase.Selecting) {
                CircularProgressIndicator(
                    modifier = Modifier.size(140.dp),
                    color = ringColor,
                    strokeWidth = 4.dp,
                )
            }
            Image(
                painter = glyph,
                contentDescription = null,
                modifier = Modifier
                    .size(126.dp)
                    .alpha(glyphAlpha),
                colorFilter = glyphColorFilter,
            )
        }
        Text(
            text = label,
            color = colors.textPrimary,
            fontSize = PlexusTypography.Button.fontSize,
            lineHeight = PlexusTypography.Button.lineHeight,
            fontWeight = PlexusTypography.Button.fontWeight,
        )
    }
}
