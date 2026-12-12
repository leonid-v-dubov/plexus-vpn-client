package ing.plexus.vpn.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ing.plexus.design.PlexusRadius
import ing.plexus.design.PlexusTypography

data class SessionStatsUiState(
    val uptimeText: String,
    val downloadText: String,
    val uploadText: String,
)

/** Compact header rendition of the live session counters. It keeps the same
 * memory-only data but avoids spending a bottom card on the fixed main
 * layout. */
@Composable
fun SessionStatsInline(
    state: SessionStatsUiState,
    uptimeLabel: String,
    downloadLabel: String,
    uploadLabel: String,
    modifier: Modifier = Modifier,
) {
    val colors = plexusSemanticColors()
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(PlexusRadius.Pill),
        color = colors.surfaceRaised,
        border = BorderStroke(1.dp, colors.borderStrong.copy(alpha = 0.35f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SessionInlineStat(
                label = uptimeLabel,
                value = state.uptimeText,
                valueColor = colors.textPrimary,
                modifier = Modifier.weight(1f),
            )
            SessionInlineStat(
                label = downloadLabel,
                value = state.downloadText,
                valueColor = colors.success,
                modifier = Modifier.weight(1f),
            )
            SessionInlineStat(
                label = uploadLabel,
                value = state.uploadText,
                valueColor = colors.accentPrimary,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun SessionInlineStat(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier,
) {
    val colors = plexusSemanticColors()
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label.uppercase(),
            color = colors.textMuted,
            fontSize = PlexusTypography.Caption.fontSize,
            lineHeight = PlexusTypography.Caption.lineHeight,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = value,
            color = valueColor,
            fontSize = PlexusTypography.Caption.fontSize,
            lineHeight = PlexusTypography.Caption.lineHeight,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun SessionStatsCard(
    state: SessionStatsUiState,
    uptimeLabel: String,
    downloadLabel: String,
    uploadLabel: String,
    modifier: Modifier = Modifier,
) {
    val colors = plexusSemanticColors()
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(PlexusRadius.Card),
        color = colors.surfaceRaised,
        border = BorderStroke(1.dp, colors.borderStrong.copy(alpha = 0.45f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SessionStatColumn(
                label = uptimeLabel,
                value = state.uptimeText,
                valueColor = colors.textPrimary,
            )
            SessionStatsDivider()
            SessionStatColumn(
                label = downloadLabel,
                value = state.downloadText,
                valueColor = colors.success,
            )
            SessionStatsDivider()
            SessionStatColumn(
                label = uploadLabel,
                value = state.uploadText,
                valueColor = colors.accentPrimary,
            )
        }
    }
}

@Composable
private fun RowScope.SessionStatColumn(
    label: String,
    value: String,
    valueColor: Color,
) {
    val colors = plexusSemanticColors()
    Column(
        modifier = Modifier.weight(1f),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = label.uppercase(),
            color = colors.textMuted,
            fontSize = PlexusTypography.Caption.fontSize,
            lineHeight = PlexusTypography.Caption.lineHeight,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = value,
            color = valueColor,
            fontSize = PlexusTypography.Title.fontSize,
            lineHeight = PlexusTypography.Title.lineHeight,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SessionStatsDivider() {
    val colors = plexusSemanticColors()
    Box(
        modifier = Modifier
            .width(1.dp)
            .height(38.dp)
            .background(colors.borderStrong.copy(alpha = 0.45f)),
    )
}
