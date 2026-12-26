package ing.plexus.vpn.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

internal enum class EndpointCountry {
    Finland,
    Russia,
    Germany,
}

internal fun endpointCountryForTitle(title: String): EndpointCountry? {
    val normalized = title.lowercase()
    return when {
        "finland" in normalized ||
            "helsinki" in normalized ||
            "finnland" in normalized ||
            "финляндия" in normalized ||
            "хельсинки" in normalized -> EndpointCountry.Finland
        "moscow" in normalized ||
            "russia" in normalized ||
            "moskau" in normalized ||
            "russland" in normalized ||
            "москва" in normalized ||
            "россия" in normalized -> EndpointCountry.Russia
        "germany" in normalized ||
            "deutschland" in normalized ||
            "frankfurt" in normalized ||
            "nuremberg" in normalized ||
            "nürnberg" in normalized ||
            "германия" in normalized ||
            "франкфурт" in normalized ||
            "нюрнберг" in normalized -> EndpointCountry.Germany
        else -> null
    }
}

@Composable
internal fun EndpointFlag(
    country: EndpointCountry,
    modifier: Modifier = Modifier,
    width: androidx.compose.ui.unit.Dp = 22.dp,
    height: androidx.compose.ui.unit.Dp = 15.dp,
) {
    val colors = plexusSemanticColors()
    val shape = RoundedCornerShape(3.dp)
    Surface(
        modifier = modifier.size(width = width, height = height),
        shape = shape,
        border = BorderStroke(1.dp, colors.border),
    ) {
        Canvas(modifier = Modifier.fillMaxSize().clip(shape)) {
            when (country) {
                EndpointCountry.Finland -> drawFinlandFlag()
                EndpointCountry.Russia -> drawRussiaFlag()
                EndpointCountry.Germany -> drawGermanyFlag()
            }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawFinlandFlag() {
    val blue = Color(0xFF002F6C)
    drawRect(Color.White)
    drawRect(
        color = blue,
        topLeft = Offset(size.width * 5f / 18f, 0f),
        size = Size(size.width * 3f / 18f, size.height),
    )
    drawRect(
        color = blue,
        topLeft = Offset(0f, size.height * 4f / 11f),
        size = Size(size.width, size.height * 3f / 11f),
    )
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawRussiaFlag() {
    val stripeHeight = size.height / 3f
    drawRect(color = Color.White, size = Size(size.width, stripeHeight))
    drawRect(
        color = Color(0xFF0039A6),
        topLeft = Offset(0f, stripeHeight),
        size = Size(size.width, stripeHeight),
    )
    drawRect(
        color = Color(0xFFD52B1E),
        topLeft = Offset(0f, stripeHeight * 2f),
        size = Size(size.width, size.height - stripeHeight * 2f),
    )
}
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawGermanyFlag() {
    val stripeHeight = size.height / 3f
    drawRect(color = Color.Black, size = Size(size.width, stripeHeight))
    drawRect(
        color = Color(0xFFDD0000),
        topLeft = Offset(0f, stripeHeight),
        size = Size(size.width, stripeHeight),
    )
    drawRect(
        color = Color(0xFFFFCE00),
        topLeft = Offset(0f, stripeHeight * 2f),
        size = Size(size.width, size.height - stripeHeight * 2f),
    )
}
