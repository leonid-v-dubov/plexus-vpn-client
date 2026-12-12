package ing.plexus.vpn.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ing.plexus.design.PlexusRadius
import ing.plexus.design.PlexusTypography
import kotlin.math.roundToInt

/** Piecewise-linear mapping between the slider's normalized position and the
 * pause duration. The seven stops split the track into equal segments; inside a
 * segment values interpolate linearly and then snap to a coarser grid the
 * larger the duration gets (1 min below an hour, 5 min below two, 15 min above). */
object PauseSliderScale {
    val StopMinutes = intArrayOf(5, 15, 30, 60, 120, 240, 480)

    fun posToMinutes(fraction: Float): Int {
        val f = fraction.coerceIn(0f, 1f)
        if (f >= 1f) return StopMinutes.last()
        val segment = f * (StopMinutes.size - 1)
        val index = segment.toInt().coerceIn(0, StopMinutes.size - 2)
        val raw = StopMinutes[index] + (segment - index) * (StopMinutes[index + 1] - StopMinutes[index])
        return when {
            raw <= 60f -> raw.roundToInt()
            raw <= 120f -> (raw / 5f).roundToInt() * 5
            else -> (raw / 15f).roundToInt() * 15
        }.coerceIn(StopMinutes.first(), StopMinutes.last())
    }

    fun minutesToPos(minutes: Int): Float {
        val m = minutes.coerceIn(StopMinutes.first(), StopMinutes.last())
        for (i in 0 until StopMinutes.size - 1) {
            if (m in StopMinutes[i]..StopMinutes[i + 1]) {
                val ratio = (m - StopMinutes[i]).toFloat() / (StopMinutes[i + 1] - StopMinutes[i])
                return (i + ratio) / (StopMinutes.size - 1)
            }
        }
        return 0f
    }
}

@Composable
fun PauseValuePill(
    minutes: Int,
    hourUnit: String,
    minuteUnit: String,
    modifier: Modifier = Modifier,
) {
    val colors = plexusSemanticColors()
    val text = buildAnnotatedString {
        append((minutes / 60).toString())
        withStyle(SpanStyle(color = colors.textMuted)) { append(" $hourUnit ") }
        append((minutes % 60).toString().padStart(2, '0'))
        withStyle(SpanStyle(color = colors.textMuted)) { append(" $minuteUnit") }
    }
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(PlexusRadius.Control),
        color = colors.surfaceRaised,
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.06f)),
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
            style = TextStyle(
                fontSize = PlexusTypography.BodySmall.fontSize,
                fontWeight = FontWeight.Medium,
                fontFeatureSettings = "tnum",
                color = colors.textPrimary,
            ),
        )
    }
}

@Composable
fun PauseSliderField(
    fraction: Float,
    onFractionChange: (Float) -> Unit,
    tickLabels: List<String>,
    modifier: Modifier = Modifier,
) {
    val colors = plexusSemanticColors()
    val selectedMinutes = PauseSliderScale.posToMinutes(fraction)
    val trackColor = colors.surfaceRaised
    val fillColor = colors.accentPrimary
    val gripColor = colors.textMuted
    Column(modifier = modifier) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        onFractionChange((offset.x / size.width).coerceIn(0f, 1f))
                    }
                }
                .pointerInput(Unit) {
                    detectDragGestures { change, _ ->
                        change.consume()
                        onFractionChange((change.position.x / size.width).coerceIn(0f, 1f))
                    }
                },
        ) {
            val trackHeight = 12.dp.toPx()
            val centerY = size.height / 2f
            val trackTop = centerY - trackHeight / 2f
            drawRoundRect(
                color = trackColor,
                topLeft = Offset(0f, trackTop),
                size = Size(size.width, trackHeight),
                cornerRadius = CornerRadius(trackHeight / 2f),
            )
            drawRoundRect(
                color = fillColor,
                topLeft = Offset(0f, trackTop),
                size = Size(size.width * fraction, trackHeight),
                cornerRadius = CornerRadius(trackHeight / 2f),
            )
            val thumbWidth = 14.dp.toPx()
            val thumbHeight = 26.dp.toPx()
            val thumbCenterX = (size.width * fraction).coerceIn(thumbWidth / 2f, size.width - thumbWidth / 2f)
            drawRoundRect(
                color = Color.White,
                topLeft = Offset(thumbCenterX - thumbWidth / 2f, centerY - thumbHeight / 2f),
                size = Size(thumbWidth, thumbHeight),
                cornerRadius = CornerRadius(5.dp.toPx()),
            )
            drawRoundRect(
                color = gripColor,
                topLeft = Offset(thumbCenterX - 1.dp.toPx(), centerY - 6.dp.toPx()),
                size = Size(2.dp.toPx(), 12.dp.toPx()),
                cornerRadius = CornerRadius(1.dp.toPx()),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            PauseSliderScale.StopMinutes.forEachIndexed { index, stopMinutes ->
                val active = stopMinutes == selectedMinutes
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.clickable {
                        onFractionChange(PauseSliderScale.minutesToPos(stopMinutes))
                    },
                ) {
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .height(5.dp)
                            .background(if (active) fillColor else colors.textMuted.copy(alpha = 0.5f)),
                    )
                    Spacer(modifier = Modifier.height(5.dp))
                    Text(
                        text = tickLabels.getOrElse(index) { stopMinutes.toString() },
                        fontSize = 11.sp,
                        color = if (active) colors.textPrimary else colors.textMuted,
                        fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
