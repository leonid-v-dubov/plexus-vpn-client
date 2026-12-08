package ing.plexus.vpn.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import ing.plexus.design.PlexusTypography
import ing.plexus.vpn.core.control.ConnectionPhase

private val ButtonSize = 152.dp
private val TileSize = 136.dp
private val TileCornerRadius = 24.dp
private val RingCornerRadius = 30.dp
private val RingStrokeWidth = 4.dp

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
    val tileAlpha = when (phase) {
        ConnectionPhase.Connected -> 1f
        ConnectionPhase.Connecting, ConnectionPhase.Reconnecting, ConnectionPhase.Selecting -> 0.82f
        else -> 0.68f
    }
    val tileColorFilter = if (phase == ConnectionPhase.Connected) {
        null
    } else {
        ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })
    }
    val connecting = phase == ConnectionPhase.Connecting ||
        phase == ConnectionPhase.Reconnecting ||
        phase == ConnectionPhase.Selecting
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier.size(ButtonSize),
            contentAlignment = Alignment.Center,
        ) {
            val strokeWidthPx = with(androidx.compose.ui.platform.LocalDensity.current) { RingStrokeWidth.toPx() }
            Canvas(modifier = Modifier.size(ButtonSize)) {
                val inset = strokeWidthPx / 2f
                drawRoundRect(
                    color = ringColor,
                    topLeft = Offset(inset, inset),
                    size = Size(size.width - strokeWidthPx, size.height - strokeWidthPx),
                    cornerRadius = CornerRadius(RingCornerRadius.toPx()),
                    style = Stroke(width = strokeWidthPx),
                )
            }
            if (connecting) {
                val transition = rememberInfiniteTransition(label = "connectRing")
                val angle by transition.animateFloat(
                    initialValue = 0f,
                    targetValue = 360f,
                    animationSpec = infiniteRepeatable(tween(durationMillis = 1400, easing = LinearEasing)),
                    label = "angle",
                )
                Canvas(modifier = Modifier.size(ButtonSize)) {
                    val inset = strokeWidthPx / 2f
                    rotate(angle) {
                        drawRoundRect(
                            brush = Brush.sweepGradient(
                                colors = listOf(Color.Transparent, ringColor),
                                center = center,
                            ),
                            topLeft = Offset(inset, inset),
                            size = Size(size.width - strokeWidthPx, size.height - strokeWidthPx),
                            cornerRadius = CornerRadius(RingCornerRadius.toPx()),
                            style = Stroke(width = strokeWidthPx),
                        )
                    }
                }
            }
            Box(
                modifier = Modifier
                    .size(TileSize)
                    .clip(RoundedCornerShape(TileCornerRadius))
                    .clickable(enabled = enabled, onClick = onClick)
                    .alpha(if (enabled) 1f else 0.45f)
                    .semantics { contentDescription = accessibilityLabel },
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = glyph,
                    contentDescription = null,
                    modifier = Modifier
                        .size(TileSize)
                        .alpha(tileAlpha),
                    colorFilter = tileColorFilter,
                )
            }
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
