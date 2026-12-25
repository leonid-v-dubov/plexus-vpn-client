package ing.plexus.vpn.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import kotlinx.coroutines.delay

private val SplashBackground = Color(0xFF101010)

/** Width/height ratio of the tunnel artwork; the launch miniature keeps the
 * poster shape and the expansion morphs it into the full-screen crop. */
private const val ArtworkAspect = 576f / 1024f

/**
 * Brand splash continuing the Android system splash inside the app: the
 * system splash already shows the tunnel artwork as a small centered poster,
 * this overlay picks it up at the same size and expands the frame until it
 * fills the screen, holds briefly and crossfades into the main content.
 * Shown only on cold start; purely visual and never blocks input or app
 * initialization.
 */
@Composable
fun EntrySplashOverlay(
    artwork: Painter,
    onFinished: () -> Unit,
) {
    val expand = remember { Animatable(0f) }
    val fade = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        expand.animateTo(1f, tween(durationMillis = 700, easing = FastOutSlowInEasing))
        delay(450)
        fade.animateTo(0f, tween(durationMillis = 400))
        onFinished()
    }
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .alpha(fade.value)
            .background(SplashBackground),
        contentAlignment = Alignment.Center,
    ) {
        val startHeight = maxHeight * 0.32f
        val startWidth = startHeight * ArtworkAspect
        val t = expand.value
        val width = lerp(startWidth, maxWidth, t)
        val height = lerp(startHeight, maxHeight, t)
        val corner = lerp(28.dp, 0.dp, t)
        Box(
            modifier = Modifier
                .size(width, height)
                .clip(RoundedCornerShape(corner)),
        ) {
            Image(
                painter = artwork,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
