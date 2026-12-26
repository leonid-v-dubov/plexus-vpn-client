package ing.plexus.vpn.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ing.plexus.design.PlexusRadius
import ing.plexus.design.PlexusTypography
import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointHealth

@Composable
fun EndpointRow(
    endpoint: Endpoint,
    selected: Boolean,
    latencyText: String,
    latencyMs: Int?,
    summaryText: String,
    speedTestState: SpeedTestRowState,
    speedTestContentDescription: String,
    speedTestProviderLabel: String,
    speedTestFailedLabel: String,
    onSpeedTestClick: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    showSpeedTest: Boolean = true,
    leadingContent: (@Composable () -> Unit)? = null,
    latencyLeadingContent: (@Composable () -> Unit)? = null,
) {
    val colors = plexusSemanticColors()
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f),
        shape = RoundedCornerShape(PlexusRadius.Control),
        color = if (selected) colors.surfaceRaised else colors.surface,
        border = BorderStroke(1.5.dp, if (selected) colors.accentBrand else colors.border),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .selectable(
                    selected = selected,
                    enabled = enabled,
                    role = Role.RadioButton,
                    onClick = onClick,
                )
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(40.dp)
                    .background(if (selected) colors.accentBrand else Color.Transparent, RoundedCornerShape(PlexusRadius.Pill)),
            )
            if (leadingContent != null) {
                leadingContent()
            } else {
                endpointCountryForTitle(endpoint.title)?.let { country ->
                    EndpointFlag(country = country)
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = endpoint.title,
                    color = colors.textPrimary,
                    fontSize = PlexusTypography.BodySmall.fontSize,
                    lineHeight = PlexusTypography.BodySmall.lineHeight,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    latencyLeadingContent?.invoke()
                    Text(
                        text = latencyText,
                        color = latencyColor(colors, latencyMs, endpoint.health),
                        fontSize = PlexusTypography.Caption.fontSize,
                        lineHeight = PlexusTypography.Caption.lineHeight,
                        maxLines = 2,
                    )
                }
            }
            if (showSpeedTest) {
                SpeedTestAction(
                    state = speedTestState,
                    enabled = enabled,
                    contentDescription = speedTestContentDescription,
                    providerLabel = speedTestProviderLabel,
                    failedLabel = speedTestFailedLabel,
                    onClick = onSpeedTestClick,
                )
            }
        }
    }
}

/** Latency color coding: green under 120 ms, yellow under 300 ms, red beyond.
 *  Passive health evidence caps the tint so a stale good latency cannot make a
 *  failing endpoint look healthy. */
private fun latencyColor(
    colors: ing.plexus.design.PlexusSemanticColors,
    latencyMs: Int?,
    health: EndpointHealth,
): Color = when {
    health == EndpointHealth.Down -> colors.error
    health == EndpointHealth.Degraded -> colors.warning
    latencyMs == null -> colors.textMuted
    latencyMs < 120 -> colors.success
    latencyMs < 300 -> colors.warning
    else -> colors.error
}
