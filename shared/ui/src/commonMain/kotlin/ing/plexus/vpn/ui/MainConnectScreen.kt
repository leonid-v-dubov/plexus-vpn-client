package ing.plexus.vpn.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ing.plexus.design.PlexusRadius
import ing.plexus.design.PlexusTypography
import ing.plexus.vpn.core.control.ConnectionPhase
import ing.plexus.vpn.core.control.ConnectionSnapshot
import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointHealth
import ing.plexus.vpn.core.domain.TransportProtocol

@Composable
fun MainConnectScreen(
    strings: ConnectScreenStrings,
    snapshot: ConnectionSnapshot,
    errorMessage: String?,
    endpointTitle: String?,
    onConnectClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = plexusSemanticColors()
    var showSettingsPlaceholder by remember { mutableStateOf(false) }
    val endpoint = Endpoint(
        id = "reality-msk",
        title = endpointTitle ?: strings.endpointTitle,
        protocol = TransportProtocol.VlessReality,
        health = EndpointHealth.Unknown,
        multiHop = true,
    )
    val buttonLabel = when (snapshot.phase) {
        ConnectionPhase.Connected -> strings.connected
        ConnectionPhase.Connecting, ConnectionPhase.Reconnecting -> strings.connecting
        ConnectionPhase.Error -> strings.connectionFailed
        else -> strings.connect
    }
    val status = when (snapshot.phase) {
        ConnectionPhase.Connected -> strings.connected
        ConnectionPhase.Connecting, ConnectionPhase.Reconnecting -> strings.connecting
        ConnectionPhase.Error -> strings.connectionFailed
        else -> strings.disconnected
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .safeDrawingPadding()
                .widthIn(max = 480.dp)
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = strings.appName,
                    modifier = Modifier.weight(1f),
                    color = colors.textPrimary,
                    fontSize = PlexusTypography.Title.fontSize,
                    lineHeight = PlexusTypography.Title.lineHeight,
                    fontWeight = FontWeight.SemiBold,
                )
                TextButton(onClick = { showSettingsPlaceholder = true }) {
                    Text(strings.settings)
                }
            }
            ConnectButton(
                phase = snapshot.phase,
                label = buttonLabel,
                accessibilityLabel = "$status. $buttonLabel",
                onClick = onConnectClick,
                modifier = Modifier.padding(top = 24.dp),
            )
            Text(
                text = status,
                modifier = Modifier.padding(top = 8.dp),
                color = colors.textPrimary,
                fontSize = PlexusTypography.Headline.fontSize,
                lineHeight = PlexusTypography.Headline.lineHeight,
                fontWeight = PlexusTypography.Headline.fontWeight,
            )
            Text(
                text = endpoint.title,
                modifier = Modifier.padding(top = 4.dp),
                color = colors.textMuted,
                fontSize = PlexusTypography.BodySmall.fontSize,
                lineHeight = PlexusTypography.BodySmall.lineHeight,
            )
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 20.dp),
                shape = RoundedCornerShape(PlexusRadius.Card),
                color = colors.surface,
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    EndpointRow(
                        endpoint = endpoint,
                        latencyText = strings.latencyUnknown,
                        healthText = strings.healthUnknown,
                        summaryText = strings.endpointSummary,
                    )
                    Text(
                        text = strings.quotaSummary,
                        color = colors.textMuted,
                        fontSize = PlexusTypography.Caption.fontSize,
                        lineHeight = PlexusTypography.Caption.lineHeight,
                    )
                }
            }
            if (!errorMessage.isNullOrBlank()) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                    shape = RoundedCornerShape(PlexusRadius.Control),
                    color = colors.errorTint,
                ) {
                    Text(
                        text = errorMessage,
                        modifier = Modifier.padding(12.dp),
                        color = colors.error,
                        fontSize = PlexusTypography.BodySmall.fontSize,
                        lineHeight = PlexusTypography.BodySmall.lineHeight,
                    )
                }
            }
        }
    }
    if (showSettingsPlaceholder) {
        AlertDialog(
            onDismissRequest = { showSettingsPlaceholder = false },
            confirmButton = {
                TextButton(onClick = { showSettingsPlaceholder = false }) {
                    Text(strings.close)
                }
            },
            title = { Text(strings.settings) },
            text = { Text(strings.settingsUnavailable) },
        )
    }
}
