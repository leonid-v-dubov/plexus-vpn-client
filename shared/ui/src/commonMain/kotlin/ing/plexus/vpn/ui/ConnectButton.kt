package ing.plexus.vpn.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import ing.plexus.design.PlexusTypography
import ing.plexus.vpn.core.control.ConnectionPhase
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val ButtonSize = 152.dp
private val TileSize = 136.dp
private val TileCornerRadius = 24.dp
private val RingCornerRadius = 30.dp
private val RingStrokeWidth = 4.dp
private val ConnectedGlowSize = 242.dp
private val SunnyCore = Color(0xFFFFE082)
private val ConnectedGlow = Color(0xFFFFD500)
private val SunbeamCore = Color(0xFFFFF0A8)

@Composable
fun ConnectButton(
    phase: ConnectionPhase,
    label: String,
    accessibilityLabel: String,
    glyph: Painter,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    showLabel: Boolean = true,
) {
    val colors = plexusSemanticColors()
    val ringColor = when (phase) {
        ConnectionPhase.Connected -> colors.success
        ConnectionPhase.Error -> colors.error
        ConnectionPhase.Degraded -> colors.warning
        ConnectionPhase.Connecting, ConnectionPhase.Reconnecting, ConnectionPhase.Selecting -> colors.success
        else -> colors.textMuted
    }
    val litTile = phase == ConnectionPhase.Connected
    val tileSaturation by animateFloatAsState(
        targetValue = if (litTile) 1f else 0f,
        animationSpec = tween(durationMillis = if (litTile) 2000 else 500),
        label = "tileSaturation",
    )
    val tileAlpha = 0.68f + 0.32f * tileSaturation
    val tileColorFilter = if (tileSaturation > 0.995f) {
        null
    } else {
        ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(tileSaturation) })
    }
    val connected = phase == ConnectionPhase.Connected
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
            if (!connected) {
                val strokeWidthPx = with(androidx.compose.ui.platform.LocalDensity.current) { RingStrokeWidth.toPx() }
                Canvas(modifier = Modifier.size(ButtonSize)) {
                    val inset = strokeWidthPx / 2f
                    drawRoundRect(
                        color = if (connecting) ringColor.copy(alpha = 0.3f) else ringColor,
                        topLeft = Offset(inset, inset),
                        size = Size(size.width - strokeWidthPx, size.height - strokeWidthPx),
                        cornerRadius = CornerRadius(RingCornerRadius.toPx()),
                        style = Stroke(width = strokeWidthPx),
                    )
                }
            }
            if (connecting) {
                OrbitingRingGlow(color = ringColor, durationMillis = 1800)
            }
            if (connected) {
                ConnectedSunGlow()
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
        if (showLabel) {
            Text(
                text = label,
                color = colors.textPrimary,
                fontSize = PlexusTypography.Button.fontSize,
                lineHeight = PlexusTypography.Button.lineHeight,
                fontWeight = PlexusTypography.Button.fontWeight,
            )
        }
    }
}

@Composable
private fun ConnectedSunGlow() {
    val transition = rememberInfiniteTransition(label = "connectedSunGlow")
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulse",
    )
    Canvas(modifier = Modifier.requiredSize(ConnectedGlowSize)) {
        val maxRadius = size.minDimension / 2f
        val haloRadius = maxRadius * (0.94f + 0.05f * pulse)
        val lift = 0.06f * pulse
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0.0f to SunbeamCore.copy(alpha = 0.60f + lift),
                    0.38f to ConnectedGlow.copy(alpha = 0.43f + lift),
                    0.62f to ConnectedGlow.copy(alpha = 0.24f + lift),
                    0.84f to ConnectedGlow.copy(alpha = 0.08f),
                    1.0f to Color.Transparent,
                ),
                center = center,
                radius = haloRadius,
            ),
            radius = haloRadius,
            center = center,
        )

        val rayCount = 20
        val innerBase = 4.dp.toPx()
        for (i in 0 until rayCount) {
            val seed = ((i * 37) % 11) / 10f
            val cardinal = i % (rayCount / 4) == 0
            val angle = i * 2.0 * PI / rayCount + (seed - 0.5) * 0.035
            val lengthFactor = when {
                cardinal -> 0.98f
                i % 3 == 0 -> 0.90f
                i % 3 == 1 -> 0.82f
                else -> 0.87f
            } + seed * 0.04f
            val length = maxRadius * lengthFactor * (0.96f + 0.04f * pulse)
            val width = if (cardinal) {
                (7.0f + seed * 2.5f).dp.toPx()
            } else {
                (4.5f + seed * 4.0f).dp.toPx()
            }
            val alpha = ((if (cardinal) 0.86f else 0.68f) + 0.14f * pulse).coerceAtMost(1f)
            drawSunbeam(
                center = center,
                angle = angle,
                length = length,
                innerRadius = innerBase + seed * 8.dp.toPx(),
                halfWidth = width * 2.2f,
                color = ConnectedGlow,
                alphaScale = alpha * 0.42f,
            )
            drawSunbeam(
                center = center,
                angle = angle,
                length = length,
                innerRadius = innerBase + seed * 8.dp.toPx(),
                halfWidth = width * 0.62f,
                color = SunbeamCore,
                alphaScale = alpha,
            )
        }
    }
}

private fun DrawScope.drawSunbeam(
    center: Offset,
    angle: Double,
    length: Float,
    innerRadius: Float,
    halfWidth: Float,
    color: Color,
    alphaScale: Float,
) {
    val dx = cos(angle).toFloat()
    val dy = sin(angle).toFloat()
    val px = -dy
    val py = dx
    val baseX = center.x + dx * innerRadius
    val baseY = center.y + dy * innerRadius
    val path = Path().apply {
        moveTo(baseX + px * halfWidth, baseY + py * halfWidth)
        lineTo(center.x + dx * length, center.y + dy * length)
        lineTo(baseX - px * halfWidth, baseY - py * halfWidth)
        close()
    }
    drawPath(
        path = path,
        brush = Brush.radialGradient(
            colorStops = arrayOf(
                0.0f to color.copy(alpha = 0.58f * alphaScale),
                0.45f to color.copy(alpha = 0.38f * alphaScale),
                0.80f to color.copy(alpha = 0.13f * alphaScale),
                1.0f to Color.Transparent,
            ),
            center = center,
            radius = length,
        ),
    )
}

@Composable
private fun OrbitingRingGlow(
    color: Color,
    durationMillis: Int,
) {
    val strokeWidthPx = with(androidx.compose.ui.platform.LocalDensity.current) { RingStrokeWidth.toPx() }
    val transition = rememberInfiniteTransition(label = "connectGlow")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(durationMillis = durationMillis, easing = LinearEasing)),
        label = "orbit",
    )
    Canvas(modifier = Modifier.size(ButtonSize)) {
        val inset = strokeWidthPx / 2f
        val rectWidth = size.width - strokeWidthPx
        val rectHeight = size.height - strokeWidthPx
        val radiusPx = RingCornerRadius.toPx()
        val headRadius = strokeWidthPx * 1.1f
        val haloRadius = strokeWidthPx * 5f
        val tailSamples = 36
        val tailFraction = 0.22f
        val origin = Offset(inset, inset)
        val glow = neonColor(color)
        for (comet in 0..1) {
            val headT = progress + comet * 0.5f
            for (i in tailSamples downTo 1) {
                val back = i.toFloat() / tailSamples * tailFraction
                val pos = roundedRectPoint(headT - back, rectWidth, rectHeight, radiusPx) + origin
                val fade = 1f - i.toFloat() / tailSamples
                drawCircle(
                    color = glow.copy(alpha = fade * fade * 0.5f),
                    radius = headRadius * (0.45f + 0.55f * fade),
                    center = pos,
                )
            }
            val head = roundedRectPoint(headT, rectWidth, rectHeight, radiusPx) + origin
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(glow.copy(alpha = 0.5f), Color.Transparent),
                    center = head,
                    radius = haloRadius,
                ),
                radius = haloRadius,
                center = head,
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(glow.copy(alpha = 0.95f), Color.Transparent),
                    center = head,
                    radius = haloRadius * 0.55f,
                ),
                radius = haloRadius * 0.55f,
                center = head,
            )
            drawCircle(color = glow, radius = headRadius * 0.7f, center = head)
            drawCircle(color = SunnyCore, radius = headRadius * 0.38f, center = head)
        }
    }
}

/** Brightened luminous variant of the ring color used by the connect glow:
 * neon reads as a saturated hot light rather than a flat paint stroke. */
private fun neonColor(color: Color): Color = Color(
    red = color.red + (1f - color.red) * 0.2f,
    green = color.green + (1f - color.green) * 0.2f,
    blue = color.blue + (1f - color.blue) * 0.2f,
    alpha = color.alpha,
)

/** Point on the perimeter of a rounded rectangle at fraction [t] of the full
 * loop, walking clockwise along the top edge first. Used by the connect glow
 * animation to orbit the state ring. */
private fun roundedRectPoint(t: Float, width: Float, height: Float, radius: Float): Offset {
    val straightH = width - 2f * radius
    val straightV = height - 2f * radius
    val arcLen = (PI / 2.0).toFloat() * radius
    val perimeter = 2f * straightH + 2f * straightV + 4f * arcLen
    var d = ((t % 1f) + 1f) % 1f * perimeter
    if (d < straightH) return Offset(radius + d, 0f)
    d -= straightH
    if (d < arcLen) {
        val angle = -PI / 2.0 + d / radius
        return Offset(
            width - radius + (radius * cos(angle)).toFloat(),
            radius + (radius * sin(angle)).toFloat(),
        )
    }
    d -= arcLen
    if (d < straightV) return Offset(width, radius + d)
    d -= straightV
    if (d < arcLen) {
        val angle = d / radius
        return Offset(
            width - radius + (radius * cos(angle)).toFloat(),
            height - radius + (radius * sin(angle)).toFloat(),
        )
    }
    d -= arcLen
    if (d < straightH) return Offset(width - radius - d, height)
    d -= straightH
    if (d < arcLen) {
        val angle = PI / 2.0 + d / radius
        return Offset(
            radius + (radius * cos(angle)).toFloat(),
            height - radius + (radius * sin(angle)).toFloat(),
        )
    }
    d -= arcLen
    if (d < straightV) return Offset(0f, height - radius - d)
    d -= straightV
    val angle = PI + d / radius
    return Offset(
        radius + (radius * cos(angle)).toFloat(),
        radius + (radius * sin(angle)).toFloat(),
    )
}
