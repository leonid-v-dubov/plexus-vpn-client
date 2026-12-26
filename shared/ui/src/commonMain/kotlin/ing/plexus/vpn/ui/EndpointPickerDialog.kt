package ing.plexus.vpn.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import ing.plexus.design.PlexusRadius
import ing.plexus.design.PlexusTypography
import ing.plexus.vpn.core.control.TransportFailoverPolicy
import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.TransportProtocol

/** Plexus-styled endpoint picker. The main screen stays compact while the
 * potentially long server inventory lives in a modal surface; only this popup
 * may scroll when future inventories outgrow it. */
@Composable
fun EndpointPickerDialog(
    title: String,
    closeLabel: String,
    fastestEuLabel: String,
    fastestEuSelected: Boolean,
    fastestEuTarget: Endpoint?,
    endpoints: List<Endpoint>,
    selectedEndpointId: String?,
    speedTestStates: Map<String, SpeedTestRowState>,
    speedTestContentDescription: String,
    speedTestProviderLabel: String,
    speedTestFailedLabel: String,
    latencyUnknown: String,
    refreshLabel: String,
    refreshingLabel: String,
    refreshing: Boolean,
    onRefreshClick: () -> Unit,
    onSelectEndpoint: (String) -> Unit,
    onSpeedTestClick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = plexusSemanticColors()
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.widthIn(max = 430.dp),
            shape = RoundedCornerShape(PlexusRadius.Card),
            color = colors.surface,
            border = BorderStroke(1.dp, colors.borderStrong),
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = title,
                        modifier = Modifier.weight(1f),
                        color = colors.textPrimary,
                        fontSize = PlexusTypography.BodySmall.fontSize,
                        lineHeight = PlexusTypography.BodySmall.lineHeight,
                        fontWeight = FontWeight.SemiBold,
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = closeLabel,
                            tint = colors.textMuted,
                        )
                    }
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 430.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val target = fastestEuTarget
                    EndpointRow(
                        endpoint = Endpoint(
                            id = TransportFailoverPolicy.AutomaticFastestEuEndpointId,
                            title = fastestEuLabel,
                            protocol = target?.protocol ?: TransportProtocol.VlessReality,
                            latencyMs = target?.latencyMs,
                        ),
                        selected = fastestEuSelected,
                        latencyText = target?.let {
                            it.title + " · " + (it.latencyMs?.let { latency -> "$latency ms" } ?: latencyUnknown)
                        } ?: latencyUnknown,
                        latencyMs = target?.latencyMs,
                        latencyLeadingContent = target?.let { targetEndpoint ->
                            endpointCountryForTitle(targetEndpoint.title)?.let { country ->
                                { EndpointFlag(country = country, width = 15.dp, height = 10.dp) }
                            }
                        },
                        speedTestState = SpeedTestRowState.Idle,
                        speedTestContentDescription = speedTestContentDescription,
                        speedTestProviderLabel = speedTestProviderLabel,
                            speedTestFailedLabel = speedTestFailedLabel,
                        onSpeedTestClick = {},
                        summaryText = "",
                        enabled = target != null,
                        showSpeedTest = false,
                        leadingContent = {
                            SpeedometerGlyph(
                                tint = if (fastestEuSelected) colors.accentBrand else colors.textMuted,
                                needlePosition = 0.72f,
                            )
                        },
                        onClick = { onSelectEndpoint(TransportFailoverPolicy.AutomaticFastestEuEndpointId) },
                    )
                    endpoints.forEach { endpoint ->
                        val supported = endpoint.protocol != TransportProtocol.Unsupported
                        EndpointRow(
                            endpoint = endpoint,
                            selected = !fastestEuSelected && endpoint.id == selectedEndpointId,
                            latencyText = endpoint.latencyMs?.let { "$it ms" } ?: latencyUnknown,
                            latencyMs = endpoint.latencyMs,
                            speedTestState = speedTestStates[endpoint.id] ?: SpeedTestRowState.Idle,
                            speedTestContentDescription = speedTestContentDescription,
                            speedTestProviderLabel = speedTestProviderLabel,
                            speedTestFailedLabel = speedTestFailedLabel,
                            onSpeedTestClick = { onSpeedTestClick(endpoint.id) },
                            summaryText = "",
                            enabled = supported,
                            onClick = { onSelectEndpoint(endpoint.id) },
                        )
                    }
                }
                // The subscription refresh lives inside the server list it
                // re-fetches — a fixed dialog footer so it stays reachable no
                // matter how far the inventory scrolls.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .clip(RoundedCornerShape(PlexusRadius.Control))
                        .clickable(enabled = !refreshing, onClick = onRefreshClick)
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (refreshing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            color = colors.accentPrimary,
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = colors.accentPrimary,
                        )
                    }
                    Text(
                        text = if (refreshing) refreshingLabel else refreshLabel,
                        color = if (refreshing) colors.textMuted else colors.accentPrimary,
                        fontSize = PlexusTypography.Caption.fontSize,
                        lineHeight = PlexusTypography.Caption.lineHeight,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
