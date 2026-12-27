package ing.plexus.vpn.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp


/** Funnel glyph for the local DNS-filtering row. */
@Composable
fun DnsFilterGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(20.dp)) {
        val unit = size.minDimension / 20f
        val stroke = Stroke(width = unit * 1.55f, cap = StrokeCap.Round)
        val funnel = androidx.compose.ui.graphics.Path().apply {
            moveTo(unit * 3.6f, unit * 4f)
            lineTo(unit * 16.4f, unit * 4f)
            lineTo(unit * 11.6f, unit * 10f)
            lineTo(unit * 11.6f, unit * 15.2f)
            lineTo(unit * 8.4f, unit * 17.1f)
            lineTo(unit * 8.4f, unit * 10f)
            close()
        }
        drawPath(funnel, color = tint, style = stroke)
    }
}

/** Battery glyph for the night-saver row; material-icons-core has no battery. */
@Composable
fun NightSaverGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(20.dp)) {
        val unit = size.minDimension / 20f
        val stroke = Stroke(width = unit * 1.7f, cap = StrokeCap.Round)
        drawRoundRect(
            color = tint,
            topLeft = Offset(unit * 2.2f, unit * 5.2f),
            size = Size(unit * 13.2f, unit * 9.6f),
            cornerRadius = CornerRadius(unit * 2.1f, unit * 2.1f),
            style = stroke,
        )
        drawRoundRect(
            color = tint,
            topLeft = Offset(unit * 16.1f, unit * 8f),
            size = Size(unit * 2.1f, unit * 4f),
            cornerRadius = CornerRadius(unit * 0.8f, unit * 0.8f),
        )
        drawRoundRect(
            color = tint,
            topLeft = Offset(unit * 4.5f, unit * 7.5f),
            size = Size(unit * 6.1f, unit * 5f),
            cornerRadius = CornerRadius(unit * 1f, unit * 1f),
        )
    }
}

/** Document-with-lines glyph for the local diagnostics journal. */
@Composable
fun DiagnosticsLogGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(20.dp)) {
        val unit = size.minDimension / 20f
        val stroke = Stroke(width = unit * 1.55f, cap = StrokeCap.Round)
        drawRoundRect(
            color = tint,
            topLeft = Offset(unit * 4.3f, unit * 2.4f),
            size = Size(unit * 11.4f, unit * 15.2f),
            cornerRadius = CornerRadius(unit * 1.7f, unit * 1.7f),
            style = stroke,
        )
        listOf(6.3f, 9.7f, 13.1f).forEachIndexed { index, y ->
            drawLine(
                color = tint,
                start = Offset(unit * 6.8f, unit * y),
                end = Offset(unit * (13.2f - if (index == 2) 2.1f else 0f), unit * y),
                strokeWidth = unit * 1.45f,
                cap = StrokeCap.Round,
            )
        }
    }
}

/** Lightning-bolt glyph for the background-operation (reliability) row. */
@Composable
fun ReliabilityGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(20.dp)) {
        val unit = size.minDimension / 20f
        val stroke = Stroke(width = unit * 1.7f, cap = StrokeCap.Round)
        val bolt = androidx.compose.ui.graphics.Path().apply {
            moveTo(unit * 11.2f, unit * 1.8f)
            lineTo(unit * 5.4f, unit * 11.4f)
            lineTo(unit * 9.1f, unit * 11.4f)
            lineTo(unit * 8.4f, unit * 18.2f)
            lineTo(unit * 14.6f, unit * 8.4f)
            lineTo(unit * 10.7f, unit * 8.4f)
            close()
        }
        drawPath(bolt, color = tint, style = stroke)
    }
}

/** Diverging curved arrows for split tunneling: one shared trunk at the
 *  bottom forks into two upward arrows peeling left and right. Same geometry
 *  anchors the settings row and the main-screen split pill. */
@Composable
fun SplitArrowsGlyph(tint: Color, modifier: Modifier = Modifier, glyphSize: androidx.compose.ui.unit.Dp = 20.dp) {
    Canvas(modifier = modifier.size(glyphSize)) {
        val unit = size.minDimension / 20f
        val stroke = Stroke(width = unit * 1.55f, cap = StrokeCap.Round)
        val arrows = androidx.compose.ui.graphics.Path().apply {
            // left arrow: shared trunk base, curve peeling left, straight tip
            moveTo(unit * 10f, unit * 17.6f)
            cubicTo(unit * 10f, unit * 13.4f, unit * 6.2f, unit * 13.1f, unit * 6.2f, unit * 8.8f)
            lineTo(unit * 6.2f, unit * 4.6f)
            // left arrowhead chevron
            moveTo(unit * 4.1f, unit * 7f)
            lineTo(unit * 6.2f, unit * 4.6f)
            lineTo(unit * 8.3f, unit * 7f)
            // right arrow: same trunk base mirrored
            moveTo(unit * 10f, unit * 17.6f)
            cubicTo(unit * 10f, unit * 13.4f, unit * 13.8f, unit * 13.1f, unit * 13.8f, unit * 8.8f)
            lineTo(unit * 13.8f, unit * 4.6f)
            // right arrowhead chevron
            moveTo(unit * 11.7f, unit * 7f)
            lineTo(unit * 13.8f, unit * 4.6f)
            lineTo(unit * 15.9f, unit * 7f)
        }
        drawPath(arrows, color = tint, style = stroke)
    }
}
