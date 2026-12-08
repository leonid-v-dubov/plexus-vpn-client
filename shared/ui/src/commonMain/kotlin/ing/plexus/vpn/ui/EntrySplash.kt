package ing.plexus.vpn.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val SplashBackground = Color(0xFF303030)

/**
 * Brand splash continuing the Android system splash inside the app: the small
 * tile of the system splash grows into the large artwork, holds briefly and
 * crossfades into the main content. Shown only on cold start; purely visual
 * and never blocks input or app initialization.
 */
@Composable
fun EntrySplashOverlay(
    tile: Painter,
    onFinished: () -> Unit,
) {
    val scale = remember { Animatable(0.42f) }
    val fade = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        launch { scale.animateTo(1f, tween(durationMillis = 450, easing = FastOutSlowInEasing)) }
        delay(950)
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
        val tileSize = if (maxWidth < maxHeight) maxWidth * 0.55f else maxHeight * 0.55f
        Image(
            painter = tile,
            contentDescription = null,
            modifier = Modifier
                .size(tileSize)
                .scale(scale.value),
        )
    }
}
