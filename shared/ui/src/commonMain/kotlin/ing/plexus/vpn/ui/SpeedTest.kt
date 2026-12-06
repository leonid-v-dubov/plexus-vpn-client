package ing.plexus.vpn.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Button
import ing.plexus.design.PlexusRadius
import ing.plexus.design.PlexusTypography
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription as semanticsContentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.Canvas

/** Row-level speed test state, hoisted by the platform shell. [Measuring.progress]
 *  is the fraction of the chosen payload already fetched (0..1). */
sealed interface SpeedTestRowState {
    data object Idle : SpeedTestRowState
    /** The tunnel is being (re)established for the measurement first. */
    data object Connecting : SpeedTestRowState
    data class Measuring(val progress: Float) : SpeedTestRowState
    data class Result(val mbps: Double) : SpeedTestRowState
    data object Failed : SpeedTestRowState
}

/** Speedometer glyph — material-icons-core has no gauge, so this is hand-drawn:
 *  an arc with a needle, matching the stroke style of the neighboring icons. */
@Composable
fun SpeedometerGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(20.dp)) {
        val stroke = Stroke(width = size.minDimension * 0.11f, cap = StrokeCap.Round)
        val inset = size.minDimension * 0.08f
        drawArc(
            color = tint,
            startAngle = 150f,
            sweepAngle = 240f,
            useCenter = false,
            topLeft = androidx.compose.ui.geometry.Offset(inset, inset),
            size = androidx.compose.ui.geometry.Size(size.width - inset * 2, size.height - inset * 2),
            style = stroke,
        )
        val cx = size.width / 2f
        val cy = size.height / 2f
        val needleLen = size.minDimension * 0.30f
        val angle = Math.toRadians(-35.0)
        drawLine(
            color = tint,
            start = androidx.compose.ui.geometry.Offset(cx, cy),
            end = androidx.compose.ui.geometry.Offset(
                (cx + needleLen * kotlin.math.cos(angle)).toFloat(),
                (cy + needleLen * kotlin.math.sin(angle)).toFloat(),
            ),
            strokeWidth = size.minDimension * 0.11f,
            cap = StrokeCap.Round,
        )
        drawCircle(color = tint, radius = size.minDimension * 0.07f, center = androidx.compose.ui.geometry.Offset(cx, cy))
    }
}

@Composable
fun SpeedTestAction(
    state: SpeedTestRowState,
    enabled: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = plexusSemanticColors()
    when (state) {
        is SpeedTestRowState.Measuring -> CircularProgressIndicator(
            progress = state.progress.coerceIn(0f, 1f),
            modifier = modifier.size(20.dp),
            color = colors.accentBrand,
            strokeWidth = 2.dp,
        )
        is SpeedTestRowState.Connecting -> CircularProgressIndicator(
            modifier = modifier.size(20.dp),
            color = colors.accentBrand,
            strokeWidth = 2.dp,
        )
        is SpeedTestRowState.Result -> Text(
            text = formatMbps(state.mbps),
            modifier = modifier
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 4.dp, vertical = 2.dp),
            color = colors.accentBrand,
            fontSize = PlexusTypography.Caption.fontSize,
            lineHeight = PlexusTypography.Caption.lineHeight,
            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
            maxLines = 1,
        )
        is SpeedTestRowState.Failed -> SpeedometerGlyph(
            tint = colors.error,
            modifier = modifier
                .semantics { this.semanticsContentDescription = contentDescription }
                .clickable(enabled = enabled, onClick = onClick),
        )
        else -> SpeedometerGlyph(
            tint = if (enabled) colors.textMuted else colors.textMuted.copy(alpha = 0.5f),
            modifier = modifier
                .semantics { this.semanticsContentDescription = contentDescription }
                .clickable(enabled = enabled, onClick = onClick),
        )
    }
}

fun formatMbps(mbps: Double): String = when {
    mbps >= 100 -> "${mbps.toInt()} Mbps"
    mbps >= 10 -> "${(mbps * 10).toInt() / 10.0} Mbps"
    else -> "${(mbps * 10).toInt() / 10.0} Mbps"
}

@Composable
fun SpeedTestDialog(
    title: String,
    body: String,
    startLabel: String,
    cancelLabel: String,
    sizeChoices: List<Pair<Long, String>>,
    selectedSize: Long,
    onSelectSize: (Long) -> Unit,
    onStart: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = plexusSemanticColors()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(body)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    sizeChoices.forEach { (bytes, label) ->
                        val active = bytes == selectedSize
                        Surface(
                            shape = RoundedCornerShape(PlexusRadius.Pill),
                            color = if (active) colors.accentBrand.copy(alpha = 0.14f) else Color.Transparent,
                            border = BorderStroke(1.dp, if (active) colors.accentBrand else colors.borderStrong),
                        ) {
                            Text(
                                text = label,
                                modifier = Modifier
                                    .clickable { onSelectSize(bytes) }
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                                color = if (active) colors.textPrimary else colors.textMuted,
                                fontSize = PlexusTypography.Caption.fontSize,
                                fontWeight = if (active) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Normal,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onStart) { Text(startLabel) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(cancelLabel) }
        },
    )
}
