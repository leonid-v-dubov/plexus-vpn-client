package ing.plexus.vpn.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ing.plexus.design.PlexusRadius
import ing.plexus.design.PlexusTypography

/** Preformatted state of the compact 24-hour traffic card on the main
 *  screen. Strings arrive preformatted because byte formatting and locale
 *  resources live on the platform side. */
data class TrafficMiniUiState(
    val title: String,
    val proxyText: String,
    val bypassText: String,
    val emptyText: String,
    val proxyLabel: String,
    val bypassLabel: String,
    val bars: List<TrafficChartBar>,
)

/** Bar-chart glyph for the settings row opening the traffic statistics. */
@Composable
fun TrafficGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(20.dp)) {
        val unit = size.minDimension / 20f
        listOf(4.5f to 7f, 9f to 12f, 13.5f to 9.5f).forEach { (x, h) ->
            drawRoundRect(
                color = tint,
                topLeft = Offset(unit * x, unit * (17.5f - h)),
                size = Size(unit * 2.6f, unit * h),
                cornerRadius = CornerRadius(unit * 0.7f, unit * 0.7f),
            )
        }
        drawLine(
            color = tint,
            start = Offset(unit * 2.5f, unit * 17.8f),
            end = Offset(unit * 17.8f, unit * 17.8f),
            strokeWidth = unit * 1.3f,
        )
    }
}

/** One chart slot: proxied versus bypassed byte volume. */
data class TrafficChartBar(
    val proxyBytes: Long,
    val bypassBytes: Long,
)

/** Stacked vertical bar chart of traffic volume per time slot. The proxied
 *  share is drawn in the primary accent at the bottom, the bypassed share in
 *  warning amber on top, so the split is visible inside every bar. */
@Composable
fun TrafficStackedBarChart(
    bars: List<TrafficChartBar>,
    modifier: Modifier = Modifier,
    proxyColor: Color = plexusSemanticColors().accentPrimary,
    bypassColor: Color = plexusSemanticColors().warning,
) {
    Canvas(modifier = modifier) {
        if (bars.isEmpty()) return@Canvas
        val maxValue = bars.maxOf { it.proxyBytes + it.bypassBytes }.coerceAtLeast(1L)
        val slotWidth = size.width / bars.size
        val barWidth = (slotWidth * 0.62f).coerceAtLeast(1f)
        val cornerRadius = CornerRadius(minOf(3.dp.toPx(), barWidth / 2f))
        bars.forEachIndexed { index, bar ->
            val total = bar.proxyBytes + bar.bypassBytes
            if (total <= 0L) return@forEachIndexed
            val x = index * slotWidth + (slotWidth - barWidth) / 2f
            val proxyHeight = size.height * (bar.proxyBytes.toFloat() / maxValue)
            val bypassHeight = size.height * (bar.bypassBytes.toFloat() / maxValue)
            if (proxyHeight > 0f) {
                drawRoundRect(
                    color = proxyColor,
                    topLeft = Offset(x, size.height - proxyHeight),
                    size = Size(barWidth, proxyHeight),
                    cornerRadius = cornerRadius,
                )
            }
            if (bypassHeight > 0f) {
                drawRoundRect(
                    color = bypassColor,
                    topLeft = Offset(x, size.height - proxyHeight - bypassHeight),
                    size = Size(barWidth, bypassHeight),
                    cornerRadius = cornerRadius,
                )
            }
        }
    }
}

/** Compact main-screen card with the rolling last-24-hours consumption split.
 *  Tap-through opens the full statistics page. */
@Composable
fun TrafficMiniCard(
    title: String,
    proxyText: String,
    bypassText: String,
    emptyText: String,
    proxyLabel: String,
    bypassLabel: String,
    bars: List<TrafficChartBar>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = plexusSemanticColors()
    val empty = bars.all { it.proxyBytes + it.bypassBytes == 0L }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(PlexusRadius.Card),
        color = colors.surfaceRaised,
        border = BorderStroke(1.dp, colors.borderStrong.copy(alpha = 0.45f)),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    modifier = Modifier.weight(1f),
                    color = colors.textPrimary,
                    fontSize = PlexusTypography.Caption.fontSize,
                    lineHeight = PlexusTypography.Caption.lineHeight,
                    fontWeight = FontWeight.SemiBold,
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = colors.accentBrand,
                    modifier = Modifier.size(18.dp),
                )
            }
            if (empty) {
                Text(
                    text = emptyText,
                    modifier = Modifier.padding(top = 6.dp),
                    color = colors.textMuted,
                    fontSize = PlexusTypography.Caption.fontSize,
                    lineHeight = PlexusTypography.Caption.lineHeight,
                )
            } else {
                TrafficStackedBarChart(
                    bars = bars,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .padding(top = 8.dp),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    TrafficLegendEntry(color = colors.accentPrimary, label = proxyLabel, value = proxyText)
                    TrafficLegendEntry(color = colors.warning, label = bypassLabel, value = bypassText)
                }
            }
        }
    }
}

@Composable
fun TrafficLegendEntry(
    color: Color,
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    val colors = plexusSemanticColors()
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Canvas(modifier = Modifier.size(7.dp)) {
            drawCircle(color = color)
        }
        Text(
            text = " $label ",
            color = colors.textMuted,
            fontSize = PlexusTypography.Caption.fontSize,
            lineHeight = PlexusTypography.Caption.lineHeight,
        )
        Text(
            text = value,
            color = colors.textPrimary,
            fontSize = PlexusTypography.Caption.fontSize,
            lineHeight = PlexusTypography.Caption.lineHeight,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
