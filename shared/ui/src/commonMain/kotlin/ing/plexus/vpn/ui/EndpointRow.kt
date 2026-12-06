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

@Composable
fun EndpointRow(
    endpoint: Endpoint,
    selected: Boolean,
    latencyText: String,
    latencyMs: Int?,
    healthText: String,
    summaryText: String,
    speedTestState: SpeedTestRowState,
    speedTestContentDescription: String,
    onSpeedTestClick: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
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
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = endpoint.title,
                    color = colors.textPrimary,
                    fontSize = PlexusTypography.BodySmall.fontSize,
                    lineHeight = PlexusTypography.BodySmall.lineHeight,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                Text(
                    text = summaryText,
                    color = colors.textMuted,
                    fontSize = PlexusTypography.Caption.fontSize,
                    lineHeight = PlexusTypography.Caption.lineHeight,
                    maxLines = 2,
                )
            }
            Text(
                text = latencyText,
                color = latencyColor(colors, latencyMs),
                fontSize = PlexusTypography.Label.fontSize,
                lineHeight = PlexusTypography.Label.lineHeight,
                fontWeight = PlexusTypography.Label.fontWeight,
            )
            SpeedTestAction(
                state = speedTestState,
                enabled = enabled,
                contentDescription = speedTestContentDescription,
                onClick = onSpeedTestClick,
            )
            Surface(
                shape = RoundedCornerShape(PlexusRadius.Pill),
                color = colors.surfaceRaised,
            ) {
                Text(
                    text = healthText,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    color = colors.textMuted,
                    fontSize = PlexusTypography.Caption.fontSize,
                    lineHeight = PlexusTypography.Caption.lineHeight,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Latency color coding: green under 120 ms, yellow under 300 ms, red beyond —
 *  matching the thresholds a user actually feels on interactive traffic. */
private fun latencyColor(colors: ing.plexus.design.PlexusSemanticColors, latencyMs: Int?): Color = when {
    latencyMs == null -> colors.textMuted
    latencyMs < 120 -> colors.success
    latencyMs < 300 -> colors.warning
    else -> colors.error
}
