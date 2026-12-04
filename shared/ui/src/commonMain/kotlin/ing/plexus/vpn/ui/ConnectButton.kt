package ing.plexus.vpn.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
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
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = plexusSemanticColors()
    val ringColor = when (phase) {
        ConnectionPhase.Connected -> colors.success
        ConnectionPhase.Error -> colors.error
        ConnectionPhase.Connecting, ConnectionPhase.Reconnecting -> colors.accentPrimary
        else -> colors.textMuted
    }
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(144.dp)
                .clip(CircleShape)
                .clickable(enabled = enabled, onClick = onClick)
                .alpha(if (enabled) 1f else 0.45f)
                .semantics { contentDescription = accessibilityLabel },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.size(144.dp)) {
                drawCircle(
                    color = ringColor,
                    style = Stroke(width = 4.dp.toPx()),
                )
            }
            if (phase == ConnectionPhase.Connecting || phase == ConnectionPhase.Reconnecting) {
                CircularProgressIndicator(
                    modifier = Modifier.size(132.dp),
                    color = ringColor,
                    strokeWidth = 4.dp,
                )
            }
            Canvas(modifier = Modifier.size(44.dp)) {
                val stroke = 4.dp.toPx()
                val radius = size.minDimension * 0.30f
                val centerX = size.width / 2f
                val centerY = size.height / 2f
                drawArc(
                    color = ringColor,
                    startAngle = 300f,
                    sweepAngle = 300f,
                    useCenter = false,
                    topLeft = Offset(centerX - radius, centerY - radius),
                    size = androidx.compose.ui.geometry.Size(radius * 2f, radius * 2f),
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
                drawLine(
                    color = ringColor,
                    start = Offset(centerX, centerY - radius * 1.35f),
                    end = Offset(centerX, centerY - radius * 0.15f),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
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
