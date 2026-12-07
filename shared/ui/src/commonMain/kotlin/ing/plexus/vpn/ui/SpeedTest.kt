package ing.plexus.vpn.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import ing.plexus.design.PlexusRadius
import ing.plexus.design.PlexusTypography
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription as semanticsContentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.Canvas
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Row-level speed test state, hoisted by the platform shell. [Measuring.progress]
 *  is the fraction of the chosen payload already fetched (0..1). */
sealed interface SpeedTestRowState {
    data object Idle : SpeedTestRowState
    /** The tunnel is being (re)established for the measurement first. */
    data object Connecting : SpeedTestRowState
    data class Measuring(val progress: Float, val mbps: Double? = null, val baselineMbps: Double? = null) : SpeedTestRowState
    data class Result(val mbps: Double, val baselineMbps: Double? = null) : SpeedTestRowState
    data object Failed : SpeedTestRowState
}

/** Speedometer glyph - material-icons-core has no gauge, so this is hand-drawn:
 *  an arc with a needle, matching the stroke style of the neighboring icons. */
@Composable
fun SpeedometerGlyph(tint: Color, modifier: Modifier = Modifier, needlePosition: Float = 0.25f) {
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
        val gaugePosition = needlePosition.coerceIn(0f, 1f)
        val angle = Math.toRadians((150f + 240f * gaugePosition).toDouble())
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
    providerLabel: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = plexusSemanticColors()
    val interactiveModifier = modifier
        .semantics { this.semanticsContentDescription = contentDescription }
        .clickable(enabled = enabled, onClick = onClick)

    when (state) {
        is SpeedTestRowState.Connecting -> {
            Column(
                modifier = interactiveModifier,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    color = colors.accentBrand,
                    strokeWidth = 2.dp,
                )
            }
        }
        is SpeedTestRowState.Measuring -> {
            val liveMbps = state.mbps
            val tint = liveMbps?.let { speedColor(colors, it, state.baselineMbps) } ?: colors.accentBrand
            val transition = rememberInfiniteTransition(label = "speedtest-measuring")
            val needlePosition = transition.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 850),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "speedtest-measuring-needle",
            )
            if (liveMbps == null) {
                Column(
                    modifier = interactiveModifier,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = colors.accentBrand,
                        strokeWidth = 2.dp,
                    )
                }
            } else {
                SpeedGaugeReadout(
                    modifier = interactiveModifier,
                    tint = tint,
                    needlePosition = needlePosition.value,
                    mbps = liveMbps,
                    providerLabel = providerLabel,
                    baselineMbps = state.baselineMbps,
                    mutedColor = colors.textMuted,
                )
            }
        }
        is SpeedTestRowState.Result -> {
            val speedColor = speedColor(colors, state.mbps, state.baselineMbps)
            SpeedGaugeReadout(
                modifier = interactiveModifier,
                tint = speedColor,
                needlePosition = speedNeedlePosition(state.mbps),
                mbps = state.mbps,
                providerLabel = providerLabel,
                baselineMbps = state.baselineMbps,
                mutedColor = colors.textMuted,
            )
        }
        is SpeedTestRowState.Failed -> {
            Column(
                modifier = interactiveModifier,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                SpeedometerGlyph(
                    tint = colors.error,
                    needlePosition = 0f,
                )
                Text(
                    text = "-",
                    color = colors.error,
                    fontSize = PlexusTypography.Caption.fontSize,
                    lineHeight = PlexusTypography.Caption.lineHeight,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                    maxLines = 1,
                )
            }
        }
        else -> SpeedometerGlyph(
            tint = if (enabled) colors.textMuted else colors.textMuted.copy(alpha = 0.5f),
            modifier = interactiveModifier,
        )
    }
}


@Composable
private fun SpeedGaugeReadout(
    modifier: Modifier,
    tint: Color,
    needlePosition: Float,
    mbps: Double?,
    providerLabel: String,
    baselineMbps: Double?,
    mutedColor: Color,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        SpeedometerGlyph(
            tint = tint,
            needlePosition = needlePosition,
        )
        if (mbps != null) {
            Column {
                Text(
                    text = "VPN ${formatMbpsValue(mbps)} Mbps",
                    color = tint,
                    fontSize = PlexusTypography.Caption.fontSize,
                    lineHeight = PlexusTypography.Caption.lineHeight,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                    maxLines = 1,
                )
                if (baselineMbps != null) {
                    Text(
                        text = "$providerLabel ${formatMbpsValue(baselineMbps)} Mbps",
                        color = mutedColor,
                        fontSize = 8.sp,
                        lineHeight = 9.sp,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

private fun formatTestSize(mb: Float): String {
    val rounded = (mb * 10).roundToInt() / 10f
    return if (rounded == rounded.toInt().toFloat()) "${rounded.toInt()} MB" else "$rounded MB"
}

/** User-facing confidence estimate, not a metrological guarantee. Small
 *  samples are dominated by TCP/TLS ramp-up, especially on fast links, so a
 *  1 MB probe is much less reliable than a naive linear scale suggests. The
 *  logarithmic curve reflects diminishing returns: 1 MB ~45%, 5 MB ~69%,
 *  10 MB ~79%, 25 MB ~92%. */
private fun estimatedConfidencePercent(mb: Float): Int {
    val clamped = mb.coerceIn(1f, 25f)
    return (45.0 + 47.0 * ln(clamped.toDouble()) / ln(25.0)).roundToInt()
}

private fun speedColor(
    colors: ing.plexus.design.PlexusSemanticColors,
    mbps: Double,
    baselineMbps: Double? = null,
): Color {
    val baseline = baselineMbps?.takeIf { it.isFinite() && it > 0.0 }
    if (baseline != null) {
        val ratio = mbps / baseline
        return when {
            ratio < 0.5 -> colors.error
            ratio < 0.8 -> colors.warning
            else -> colors.success
        }
    }
    return when {
        mbps < 10.0 -> colors.error
        mbps < 50.0 -> colors.warning
        else -> colors.success
    }
}

private fun speedNeedlePosition(mbps: Double): Float =
    kotlin.math.sqrt((mbps.coerceAtLeast(0.0) / 200.0).coerceAtMost(1.0)).toFloat()

private fun formatMbpsValue(mbps: Double): String = when {
    mbps >= 100 -> "${mbps.toInt()}"
    else -> {
        val rounded = (mbps * 10).toInt() / 10.0
        if (rounded == rounded.toInt().toDouble()) "${rounded.toInt()}" else "$rounded"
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
    sizeLabel: String,
    sizeLessLabel: String,
    sizeAccurateLabel: String,
    sizeChoices: List<Pair<Long, String>>,
    selectedSize: Long,
    onSelectSize: (Long) -> Unit,
    onStart: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = plexusSemanticColors()
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.widthIn(max = 420.dp),
            shape = RoundedCornerShape(PlexusRadius.Card),
            color = colors.surface,
            border = BorderStroke(1.dp, colors.borderStrong),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = title,
                    color = colors.textPrimary,
                    fontSize = PlexusTypography.BodySmall.fontSize,
                    lineHeight = PlexusTypography.BodySmall.lineHeight,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                )
                Text(
                    text = body,
                    color = colors.textMuted,
                    fontSize = PlexusTypography.Caption.fontSize,
                    lineHeight = PlexusTypography.Caption.lineHeight,
                )
                if (sizeChoices.size >= 2) {
                    val bytesPerMb = 1024f * 1024f
                    val minMb = sizeChoices.first().first.toFloat() / bytesPerMb
                    val maxMb = sizeChoices.last().first.toFloat() / bytesPerMb
                    val selectedMb = (selectedSize.toFloat() / bytesPerMb).coerceIn(minMb, maxMb)
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = sizeLabel,
                                modifier = Modifier.weight(1f),
                                color = colors.textMuted,
                                fontSize = PlexusTypography.Caption.fontSize,
                                lineHeight = PlexusTypography.Caption.lineHeight,
                            )
                            Text(
                                text = "${formatTestSize(selectedMb)} · ~${estimatedConfidencePercent(selectedMb)}%",
                                color = colors.textPrimary,
                                fontSize = PlexusTypography.Caption.fontSize,
                                lineHeight = PlexusTypography.Caption.lineHeight,
                                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                            )
                        }
                        Slider(
                            value = selectedMb,
                            onValueChange = { value ->
                                val bytes = (value.coerceIn(minMb, maxMb) * bytesPerMb).roundToLong()
                                if (bytes != selectedSize) onSelectSize(bytes)
                            },
                            valueRange = minMb..maxMb,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = sizeLessLabel,
                                modifier = Modifier.weight(1f),
                                color = colors.textMuted,
                                fontSize = 9.sp,
                                lineHeight = 11.sp,
                                maxLines = 1,
                            )
                            Text(
                                text = sizeAccurateLabel,
                                color = colors.textMuted,
                                fontSize = 9.sp,
                                lineHeight = 11.sp,
                                maxLines = 1,
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) { Text(cancelLabel) }
                    Button(onClick = onStart) { Text(startLabel) }
                }
            }
        }
    }
}
