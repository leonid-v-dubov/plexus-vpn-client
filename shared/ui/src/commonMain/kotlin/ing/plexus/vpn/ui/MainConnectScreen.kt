package ing.plexus.vpn.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
    endpoints: List<Endpoint>,
    selectedEndpointId: String?,
    showSubscriptionInput: Boolean,
    importingSubscription: Boolean,
    refreshingSubscription: Boolean,
    profileTitle: String?,
    quotaText: String,
    refreshNotice: String?,
    brandGlyph: Painter,
    connectGlyph: Painter,
    activeFeatureText: String?,
    onConnectClick: () -> Unit,
    onSelectEndpoint: (String) -> Unit,
    onImportSubscription: (String) -> Unit,
    onCancelSubscriptionInput: () -> Unit,
    onChangeSubscription: () -> Unit,
    onRefreshSubscription: () -> Unit,
    onSettingsClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = plexusSemanticColors()
    var subscriptionInput by remember { mutableStateOf("") }
    val clipboard = LocalClipboardManager.current
    val selectedEndpoint = endpoints.firstOrNull { it.id == selectedEndpointId } ?: endpoints.firstOrNull()
    val activeEndpoint = endpoints.firstOrNull { it.id == snapshot.endpointId }
    val shownEndpoint = when (snapshot.phase) {
        ConnectionPhase.Connecting,
        ConnectionPhase.Connected,
        ConnectionPhase.Degraded,
        ConnectionPhase.Reconnecting,
        ConnectionPhase.Selecting,
        -> activeEndpoint ?: selectedEndpoint
        else -> selectedEndpoint
    }
    val buttonLabel = when (snapshot.phase) {
        ConnectionPhase.Connected, ConnectionPhase.Degraded -> strings.stop
        ConnectionPhase.Connecting, ConnectionPhase.Reconnecting, ConnectionPhase.Selecting -> strings.connecting
        else -> strings.connect
    }
    val status = when (snapshot.phase) {
        ConnectionPhase.Connected -> strings.connected
        ConnectionPhase.Degraded -> strings.degraded
        ConnectionPhase.Connecting, ConnectionPhase.Reconnecting, ConnectionPhase.Selecting -> strings.connecting
        ConnectionPhase.Error -> strings.connectionFailed
        else -> strings.disconnected
    }
    val connectEnabled = selectedEndpoint != null && selectedEndpoint.protocol != TransportProtocol.Unsupported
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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    painter = brandGlyph,
                    contentDescription = null,
                    modifier = Modifier.size(30.dp),
                )
                Text(
                    text = strings.appName,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 8.dp),
                    color = colors.textPrimary,
                    fontSize = PlexusTypography.Title.fontSize,
                    lineHeight = PlexusTypography.Title.lineHeight,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!showSubscriptionInput) {
                    TextButton(onClick = onChangeSubscription) {
                        Text(strings.changeSubscription, maxLines = 1)
                    }
                }
                IconButton(onClick = onSettingsClick) {
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = strings.settings,
                        tint = colors.textPrimary,
                    )
                }
            }
            ConnectButton(
                phase = snapshot.phase,
                label = buttonLabel,
                accessibilityLabel = "$status. $buttonLabel",
                glyph = connectGlyph,
                onClick = onConnectClick,
                enabled = connectEnabled,
                modifier = Modifier.padding(top = 22.dp),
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
                text = shownEndpoint?.title ?: strings.noSubscription,
                modifier = Modifier.padding(top = 4.dp),
                color = colors.textMuted,
                fontSize = PlexusTypography.BodySmall.fontSize,
                lineHeight = PlexusTypography.BodySmall.lineHeight,
            )
            snapshot.detail?.takeIf { it.isNotBlank() }?.let { detail ->
                Text(
                    text = detail,
                    modifier = Modifier.padding(top = 4.dp),
                    color = colors.textMuted,
                    fontSize = PlexusTypography.Caption.fontSize,
                    lineHeight = PlexusTypography.Caption.lineHeight,
                )
            }
            if (!activeFeatureText.isNullOrBlank()) {
                Surface(
                    modifier = Modifier.padding(top = 10.dp),
                    shape = RoundedCornerShape(PlexusRadius.Pill),
                    color = colors.surfaceRaised,
                    border = BorderStroke(1.dp, colors.accentBrand.copy(alpha = 0.55f)),
                ) {
                    Text(
                        text = activeFeatureText,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        color = colors.textMuted,
                        fontSize = PlexusTypography.Caption.fontSize,
                        lineHeight = PlexusTypography.Caption.lineHeight,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                    )
                }
            }
            if (showSubscriptionInput) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 20.dp),
                    shape = RoundedCornerShape(PlexusRadius.Card),
                    color = colors.surface,
                    border = BorderStroke(1.dp, colors.border),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = strings.subscriptionInputTitle,
                            color = colors.textPrimary,
                            fontSize = PlexusTypography.BodySmall.fontSize,
                            lineHeight = PlexusTypography.BodySmall.lineHeight,
                            fontWeight = FontWeight.SemiBold,
                        )
                        OutlinedTextField(
                            value = subscriptionInput,
                            onValueChange = { subscriptionInput = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text(strings.subscriptionUrlLabel) },
                            singleLine = true,
                            enabled = !importingSubscription,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(
                                onClick = { subscriptionInput = clipboard.getText()?.text.orEmpty() },
                                enabled = !importingSubscription,
                            ) {
                                Text(strings.paste)
                            }
                            if (!showSubscriptionInput || endpoints.isNotEmpty()) {
                                TextButton(onClick = onCancelSubscriptionInput, enabled = !importingSubscription) {
                                    Text(strings.cancel)
                                }
                            }
                            Button(
                                onClick = { onImportSubscription(subscriptionInput) },
                                enabled = subscriptionInput.isNotBlank() && !importingSubscription,
                            ) {
                                Text(if (importingSubscription) strings.importing else strings.importSubscription)
                            }
                        }
                    }
                }
            }
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 20.dp, bottom = 24.dp),
                shape = RoundedCornerShape(PlexusRadius.Card),
                color = colors.surface,
                border = BorderStroke(1.dp, colors.border),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = strings.endpointsTitle,
                            modifier = Modifier.weight(1f),
                            color = colors.textPrimary,
                            fontSize = PlexusTypography.BodySmall.fontSize,
                            lineHeight = PlexusTypography.BodySmall.lineHeight,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (!showSubscriptionInput) {
                            TextButton(onClick = onRefreshSubscription, enabled = !refreshingSubscription) {
                                Text(if (refreshingSubscription) strings.refreshing else strings.refresh)
                            }
                        }
                    }
                    if (endpoints.isEmpty()) {
                        Text(
                            text = strings.noEndpointsYet,
                            color = colors.textMuted,
                            fontSize = PlexusTypography.Caption.fontSize,
                            lineHeight = PlexusTypography.Caption.lineHeight,
                        )
                    } else {
                        endpoints.forEach { endpoint ->
                            val supported = endpoint.protocol != TransportProtocol.Unsupported
                            EndpointRow(
                                endpoint = endpoint,
                                selected = endpoint.id == selectedEndpoint?.id,
                                latencyText = endpoint.latencyMs?.let { "$it ms" } ?: strings.latencyUnknown,
                                healthText = when (endpoint.health) {
                                    EndpointHealth.Good -> strings.healthGood
                                    EndpointHealth.Degraded -> strings.healthDegraded
                                    EndpointHealth.Down -> strings.healthDown
                                    EndpointHealth.Unknown -> strings.healthUnknown
                                },
                                summaryText = when (endpoint.protocol) {
                                    TransportProtocol.VlessXhttp -> strings.endpointSummaryXhttp
                                    TransportProtocol.Unsupported -> strings.endpointUnsupported
                                    else -> strings.endpointSummary
                                },
                                enabled = supported,
                                onClick = { onSelectEndpoint(endpoint.id) },
                            )
                        }
                    }
                    Text(
                        text = listOfNotNull(profileTitle, quotaText).joinToString(" · "),
                        color = colors.textMuted,
                        fontSize = PlexusTypography.Caption.fontSize,
                        lineHeight = PlexusTypography.Caption.lineHeight,
                    )
                    if (!refreshNotice.isNullOrBlank()) {
                        Text(
                            text = refreshNotice,
                            color = colors.warning,
                            fontSize = PlexusTypography.Caption.fontSize,
                            lineHeight = PlexusTypography.Caption.lineHeight,
                        )
                    }
                }
            }
            if (!errorMessage.isNullOrBlank()) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 24.dp),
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
}
