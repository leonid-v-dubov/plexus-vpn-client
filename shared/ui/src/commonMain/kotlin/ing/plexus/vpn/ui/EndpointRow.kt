package ing.plexus.vpn.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ing.plexus.design.PlexusRadius
import ing.plexus.design.PlexusTypography
import ing.plexus.vpn.core.domain.Endpoint

@Composable
fun EndpointRow(
    endpoint: Endpoint,
    latencyText: String,
    healthText: String,
    summaryText: String,
    modifier: Modifier = Modifier,
) {
    val colors = plexusSemanticColors()
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(PlexusRadius.Control),
        color = colors.surface,
        border = BorderStroke(1.5.dp, colors.accentPrimary),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = endpoint.title,
                    color = colors.textPrimary,
                    fontSize = PlexusTypography.BodySmall.fontSize,
                    lineHeight = PlexusTypography.BodySmall.lineHeight,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = summaryText,
                    color = colors.textMuted,
                    fontSize = PlexusTypography.Caption.fontSize,
                    lineHeight = PlexusTypography.Caption.lineHeight,
                )
            }
            Text(
                text = latencyText,
                color = colors.textMuted,
                fontSize = PlexusTypography.Label.fontSize,
                lineHeight = PlexusTypography.Label.lineHeight,
                fontWeight = PlexusTypography.Label.fontWeight,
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
                )
            }
        }
    }
}
