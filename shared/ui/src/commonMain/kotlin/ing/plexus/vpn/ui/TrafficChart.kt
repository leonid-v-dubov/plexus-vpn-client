package ing.plexus.vpn.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ing.plexus.design.PlexusRadius
import ing.plexus.design.PlexusTypography
import kotlin.math.ceil

/** Preformatted state of the compact 24-hour traffic card on the main
 *  screen. Strings arrive preformatted because byte formatting and locale
 *  resources live on the platform side. */
data class TrafficMiniUiState(
    val title: String,
    val scaleText: String,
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
    heightScale: Float = 1f,
    scaleLineColor: Color = plexusSemanticColors().textMuted.copy(alpha = 0.55f),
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
            val proxyHeight = size.height * (bar.proxyBytes.toFloat() / maxValue) * heightScale
            val bypassHeight = size.height * (bar.bypassBytes.toFloat() / maxValue) * heightScale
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
        val maxLineY = size.height * (1f - heightScale)
        drawLine(
            color = scaleLineColor,
            start = Offset(0f, maxLineY),
            end = Offset(size.width, maxLineY),
            strokeWidth = 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 5f)),
        )
    }
}

/** Smallest "nice" byte ceiling at or above [value] from the 1/2/2.5/5 x10^n
 *  ladder, so the volume axis top and gridlines land on readable numbers. */
internal fun niceByteCeiling(value: Long): Long {
    if (value <= 0L) return 1L
    var scale = 1.0
    while (scale * 10.0 <= value.toDouble()) scale *= 10.0
    for (multiplier in doubleArrayOf(1.0, 2.0, 2.5, 5.0, 10.0)) {
        val candidate = scale * multiplier
        if (candidate >= value.toDouble()) return ceil(candidate).toLong()
    }
    return ceil(scale * 10.0).toLong()
}

private val AxisLeftGutter = 46.dp
private val AxisRightPad = 6.dp
private val AxisTopPad = 6.dp
private val AxisBottomGutter = 20.dp
private const val AxisMaxZoom = 8f

/** Zoomable time-volume chart for the statistics page: volume gridlines with
 *  byte labels on the left, adaptive time ticks below the bars, one-finger pan,
 *  pinch or button zoom and tap-to-select for exact slot details. All geometry
 *  is derived from the epoch window so labels stay glued to their bars while
 *  zooming and panning. */
@Composable
fun TrafficAxisChart(
    bars: List<TrafficChartBar>,
    startEpochSec: Long,
    endEpochSec: Long,
    viewKey: Any,
    formatBytes: (Long) -> String,
    formatTick: (startSec: Long, endSec: Long) -> String,
    zoomInDescription: String,
    zoomOutDescription: String,
    selectedIndex: Int?,
    onSelect: (Int?) -> Unit,
    modifier: Modifier = Modifier,
    proxyColor: Color = plexusSemanticColors().accentPrimary,
    bypassColor: Color = plexusSemanticColors().warning,
) {
    val colors = plexusSemanticColors()
    val fullSpan = (endEpochSec - startEpochSec).toFloat().coerceAtLeast(1f)
    // Keyed on the logical view (period), not the sliding epoch window:
    // periodic data refreshes must not throw away the user's zoom and pan.
    var zoom by remember(viewKey) { mutableStateOf(1f) }
    var viewOffsetSec by remember(viewKey) { mutableStateOf(0f) }
    val measurer = rememberTextMeasurer()

    Box(modifier = modifier) {
        Canvas(
            modifier = Modifier
                .matchParentSize()
                .pointerInput(viewKey) {
                    detectTransformGestures { centroid, pan, zoomChange, _ ->
                        val plotWidth = (size.width - AxisLeftGutter.toPx() - AxisRightPad.toPx())
                            .coerceAtLeast(1f)
                        if (zoomChange != 1f) {
                            val oldSpan = fullSpan / zoom
                            val anchorFraction = ((centroid.x - AxisLeftGutter.toPx()) / plotWidth).coerceIn(0f, 1f)
                            val anchorT = viewOffsetSec + anchorFraction * oldSpan
                            zoom = (zoom * zoomChange).coerceIn(1f, AxisMaxZoom)
                            val newSpan = fullSpan / zoom
                            val newMaxOffset = (fullSpan - newSpan).coerceAtLeast(0f)
                            viewOffsetSec = (anchorT - anchorFraction * newSpan).coerceIn(0f, newMaxOffset)
                        }
                        if (pan.x != 0f) {
                            val spanNow = fullSpan / zoom
                            val maxOff = (fullSpan - spanNow).coerceAtLeast(0f)
                            val shiftSec = pan.x / plotWidth * spanNow
                            viewOffsetSec = (viewOffsetSec - shiftSec).coerceIn(0f, maxOff)
                        }
                    }
                }
                .pointerInput(viewKey, selectedIndex) {
                    detectTapGestures { tapOffset ->
                        val leftGutter = AxisLeftGutter.toPx()
                        val plotWidth = (size.width - leftGutter - AxisRightPad.toPx()).coerceAtLeast(1f)
                        val plotBottom = AxisTopPad.toPx() +
                            (size.height - AxisTopPad.toPx() - AxisBottomGutter.toPx()).coerceAtLeast(1f)
                        if (tapOffset.x < leftGutter || tapOffset.y > plotBottom) {
                            onSelect(null)
                            return@detectTapGestures
                        }
                        val spanNow = fullSpan / zoom
                        val fraction = ((tapOffset.x - leftGutter) / plotWidth).coerceIn(0f, 1f)
                        val tappedSec = viewOffsetSec + fraction * spanNow
                        val slotSec = fullSpan / bars.size
                        val index = (tappedSec / slotSec).toInt().coerceIn(0, bars.size - 1)
                        onSelect(if (index == selectedIndex) null else index)
                    }
                },
        ) {
            if (bars.isEmpty()) return@Canvas
            val leftGutter = AxisLeftGutter.toPx()
            val rightPad = AxisRightPad.toPx()
            val topPad = AxisTopPad.toPx()
            val bottomGutter = AxisBottomGutter.toPx()
            val plotWidth = (size.width - leftGutter - rightPad).coerceAtLeast(1f)
            val plotHeight = (size.height - topPad - bottomGutter).coerceAtLeast(1f)
            val plotLeft = leftGutter
            val plotBottom = topPad + plotHeight
            val labelStyle = TextStyle(color = colors.textMuted, fontSize = 10.sp)

            val spanNow = fullSpan / zoom
            val offset = viewOffsetSec.coerceIn(0f, (fullSpan - spanNow).coerceAtLeast(0f))
            val maxValue = bars.maxOf { it.proxyBytes + it.bypassBytes }.coerceAtLeast(1L)
            val niceMax = niceByteCeiling(maxValue).toFloat()

            // Volume gridlines and byte labels.
            for (step in 1..4) {
                val fraction = step / 4f
                val y = plotBottom - plotHeight * fraction
                val label = formatBytes((niceMax * fraction).toLong())
                val measured = measurer.measure(label, labelStyle)
                val labelX = (leftGutter - 6.dp.toPx() - measured.size.width).coerceAtLeast(0f)
                val labelY = (y - measured.size.height / 2f)
                    .coerceIn(0f, (size.height - measured.size.height).coerceAtLeast(0f))
                drawText(
                    textMeasurer = measurer,
                    text = label,
                    topLeft = Offset(labelX, labelY),
                    style = labelStyle,
                )
                drawLine(
                    color = colors.borderStrong.copy(alpha = if (step == 4) 0.55f else 0.3f),
                    start = Offset(plotLeft, y),
                    end = Offset(plotLeft + plotWidth, y),
                    strokeWidth = 1f,
                )
            }
            drawLine(
                color = colors.borderStrong.copy(alpha = 0.55f),
                start = Offset(plotLeft, plotBottom),
                end = Offset(plotLeft + plotWidth, plotBottom),
                strokeWidth = 1f,
            )

            val slotSec = fullSpan / bars.size
            val slotWidthPx = plotWidth * slotSec / spanNow
            val barWidth = (slotWidthPx * 0.62f).coerceAtLeast(1f)
            val cornerRadius = CornerRadius(minOf(3.dp.toPx(), barWidth / 2f))

            fun timeToX(offsetSec: Float): Float = plotLeft + (offsetSec - offset) / spanNow * plotWidth

            clipRect(left = plotLeft, top = 0f, right = plotLeft + plotWidth, bottom = plotBottom) {
                bars.forEachIndexed { index, bar ->
                    val barStartSec = index * slotSec
                    val x = timeToX(barStartSec) + (slotWidthPx - barWidth) / 2f
                    if (x + barWidth < plotLeft || x > plotLeft + plotWidth) return@forEachIndexed
                    val total = bar.proxyBytes + bar.bypassBytes
                    if (total > 0L) {
                        val proxyHeight = plotHeight * (bar.proxyBytes / niceMax)
                        val bypassHeight = plotHeight * (bar.bypassBytes / niceMax)
                        if (proxyHeight > 0f) {
                            drawRoundRect(
                                color = proxyColor,
                                topLeft = Offset(x, plotBottom - proxyHeight),
                                size = Size(barWidth, proxyHeight),
                                cornerRadius = cornerRadius,
                            )
                        }
                        if (bypassHeight > 0f) {
                            drawRoundRect(
                                color = bypassColor,
                                topLeft = Offset(x, plotBottom - proxyHeight - bypassHeight),
                                size = Size(barWidth, bypassHeight),
                                cornerRadius = cornerRadius,
                            )
                        }
                    }
                    if (index == selectedIndex) {
                        drawRoundRect(
                            color = colors.accentBrand,
                            topLeft = Offset(x - 1.5f, 1f),
                            size = Size(barWidth + 3f, plotBottom - 1f),
                            cornerRadius = cornerRadius,
                            style = Stroke(width = 2f),
                        )
                    }
                }
            }

            // Adaptive time ticks: the densest step that keeps labels readable,
            // so zooming in progressively reveals finer time resolution.
            val minLabelSpacing = 54.dp.toPx()
            val labelStep = ceil(minLabelSpacing / slotWidthPx).toInt().coerceAtLeast(1)
            var index = 0
            while (index < bars.size) {
                val centerX = timeToX((index + 0.5f) * slotSec)
                if (centerX >= plotLeft && centerX <= plotLeft + plotWidth) {
                    val tickStart = startEpochSec + (index * slotSec).toLong()
                    val tickEnd = startEpochSec + ((index + 1) * slotSec).toLong()
                    val text = formatTick(tickStart, tickEnd)
                    val measured = measurer.measure(text, labelStyle)
                    val x = (centerX - measured.size.width / 2f)
                        .coerceIn(0f, (size.width - measured.size.width).coerceAtLeast(0f))
                    drawText(
                        textMeasurer = measurer,
                        text = text,
                        topLeft = Offset(x, plotBottom + 4.dp.toPx()),
                        style = labelStyle,
                    )
                }
                index += labelStep
            }
        }
        // Zoom controls: reliable on every input device, pinch stays for touch.
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TrafficZoomButton(
                description = zoomOutDescription,
                enabled = zoom > 1f,
                minus = true,
                onClick = {
                    val oldSpan = fullSpan / zoom
                    val anchorT = viewOffsetSec + 0.5f * oldSpan
                    zoom = (zoom / 1.8f).coerceIn(1f, AxisMaxZoom)
                    val newSpan = fullSpan / zoom
                    val newMaxOffset = (fullSpan - newSpan).coerceAtLeast(0f)
                    viewOffsetSec = (anchorT - 0.5f * newSpan).coerceIn(0f, newMaxOffset)
                },
            )
            TrafficZoomButton(
                description = zoomInDescription,
                enabled = zoom < AxisMaxZoom,
                minus = false,
                onClick = {
                    val oldSpan = fullSpan / zoom
                    val anchorT = viewOffsetSec + 0.5f * oldSpan
                    zoom = (zoom * 1.8f).coerceIn(1f, AxisMaxZoom)
                    val newSpan = fullSpan / zoom
                    val newMaxOffset = (fullSpan - newSpan).coerceAtLeast(0f)
                    viewOffsetSec = (anchorT - 0.5f * newSpan).coerceIn(0f, newMaxOffset)
                },
            )
        }
    }
}

@Composable
private fun TrafficZoomButton(
    description: String,
    enabled: Boolean,
    minus: Boolean,
    onClick: () -> Unit,
) {
    val colors = plexusSemanticColors()
    Surface(
        shape = RoundedCornerShape(PlexusRadius.Control),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.borderStrong.copy(alpha = 0.5f)),
        onClick = onClick,
        enabled = enabled,
    ) {
        Canvas(
            modifier = Modifier
                .padding(6.dp)
                .size(12.dp),
        ) {
            val tint = if (enabled) colors.textPrimary else colors.textMuted
            val cy = size.height / 2f
            drawLine(tint, Offset(size.width * 0.15f, cy), Offset(size.width * 0.85f, cy), strokeWidth = 2f)
            if (!minus) {
                val cx = size.width / 2f
                drawLine(tint, Offset(cx, size.height * 0.15f), Offset(cx, size.height * 0.85f), strokeWidth = 2f)
            }
        }
    }
}

/** Compact main-screen card with the rolling last-24-hours consumption split.
 *  Tap-through opens the full statistics page. */
@Composable
fun TrafficMiniCard(
    title: String,
    scaleText: String,
    proxyText: String,
    bypassText: String,
    emptyText: String,
    proxyLabel: String,
    bypassLabel: String,
    bars: List<TrafficChartBar>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    profileTitle: String? = null,
    quotaText: String? = null,
    quotaProgress: Float? = null,
    quotaExpiresText: String? = null,
    axisLabels: List<String> = listOf("-24 h", "-18 h", "-12 h", "-6 h", "0"),
    coverVisible: Boolean = false,
    coverContent: @Composable () -> Unit = {},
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
        Column {
            // The coverable region (header, quota expiry, chart or empty text) is
            // padded inside this box, while the box itself spans the card edge to
            // edge — so a cover overlay filling the box exactly replaces the chart
            // window down to the tick row without disturbing the layout underneath.
            Box(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(horizontal = 12.dp).padding(top = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (empty) "" else scaleText,
                    color = colors.textMuted,
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                    maxLines = 1,
                )
                Text(
                    text = title,
                    modifier = Modifier.weight(1f),
                    color = colors.textPrimary,
                    fontSize = PlexusTypography.Caption.fontSize,
                    lineHeight = PlexusTypography.Caption.lineHeight,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    maxLines = 1,
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = colors.accentBrand,
                    modifier = Modifier.size(18.dp),
                )
            }
            if (quotaExpiresText != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 5.dp),
                ) {
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = quotaExpiresText,
                        color = colors.textMuted,
                        fontSize = PlexusTypography.Caption.fontSize,
                        lineHeight = PlexusTypography.Caption.lineHeight,
                        maxLines = 1,
                    )
                }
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
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(76.dp)
                        .padding(top = 2.dp),
                ) {
                    TrafficStackedBarChart(
                        bars = bars,
                        heightScale = 1f,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
                }
                Box(modifier = Modifier.matchParentSize()) {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = coverVisible,
                        modifier = Modifier.fillMaxSize(),
                        enter = androidx.compose.animation.slideInVertically(initialOffsetY = { it }) +
                            androidx.compose.animation.fadeIn(),
                        exit = androidx.compose.animation.slideOutVertically(targetOffsetY = { it }) +
                            androidx.compose.animation.fadeOut(),
                    ) {
                        coverContent()
                    }
                }
            }
            Column(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 10.dp)) {
            if (!empty) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    repeat(25) {
                        Box(
                            modifier = Modifier
                                .width(1.dp)
                                .height(3.dp)
                                .background(colors.textMuted.copy(alpha = 0.45f)),
                        )
                    }
                }
                Row(modifier = Modifier.fillMaxWidth()) {
                    val cells = axisLabels.take(4)
                    val lastLabel = axisLabels.getOrNull(4).orEmpty()
                    cells.forEachIndexed { index, label ->
                        Box(modifier = Modifier.weight(1f)) {
                            Text(
                                text = label,
                                color = colors.textMuted,
                                fontSize = PlexusTypography.Caption.fontSize,
                                lineHeight = PlexusTypography.Caption.lineHeight,
                                maxLines = 1,
                            )
                            if (index == cells.lastIndex) {
                                Text(
                                    text = lastLabel,
                                    modifier = Modifier.align(Alignment.CenterEnd),
                                    color = colors.textMuted,
                                    fontSize = PlexusTypography.Caption.fontSize,
                                    lineHeight = PlexusTypography.Caption.lineHeight,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!empty) {
                    TrafficLegendEntry(color = colors.accentPrimary, label = proxyLabel, value = proxyText)
                    Spacer(modifier = Modifier.width(12.dp))
                    TrafficLegendEntry(color = colors.warning, label = bypassLabel, value = bypassText)
                }
                Spacer(modifier = Modifier.weight(1f))
                quotaText?.let { quota ->
                    val quotaFraction = (quotaProgress ?: 0f).coerceIn(0f, 1f)
                    val quotaColor = if (quotaProgress == null) {
                        colors.textPrimary
                    } else if (quotaFraction < 0.5f) {
                        lerp(colors.success, colors.warning, quotaFraction / 0.5f)
                    } else {
                        lerp(colors.warning, colors.error, (quotaFraction - 0.5f) / 0.5f)
                    }
                    Text(
                        text = quota,
                        color = quotaColor,
                        fontSize = PlexusTypography.Caption.fontSize,
                        lineHeight = PlexusTypography.Caption.lineHeight,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
            quotaProgress?.let { progress ->
                val fraction = progress.coerceIn(0f, 1f)
                val trackColor = colors.border
                val levelColors = listOf(colors.success, colors.warning, colors.error)
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 7.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(PlexusRadius.Pill)),
                ) {
                    drawRect(color = trackColor)
                    if (fraction > 0f) {
                        drawRect(
                            brush = Brush.horizontalGradient(
                                colors = levelColors,
                                startX = 0f,
                                endX = size.width,
                            ),
                            size = Size(size.width * fraction, size.height),
                        )
                    }
                }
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
