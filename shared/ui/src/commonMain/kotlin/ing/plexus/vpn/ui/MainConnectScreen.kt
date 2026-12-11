package ing.plexus.vpn.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ing.plexus.design.PlexusRadius
import ing.plexus.design.PlexusTypography
import ing.plexus.vpn.core.control.ConnectionPhase
import ing.plexus.vpn.core.control.ConnectionSnapshot
import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.TransportProtocol

@Composable
fun MainConnectScreen(
    strings: ConnectScreenStrings,
    snapshot: ConnectionSnapshot,
    errorMessage: String?,
    endpoints: List<Endpoint>,
    selectedEndpointId: String?,
    hasSubscription: Boolean,
    refreshingSubscription: Boolean,
    profileTitle: String?,
    quotaText: String,
    quotaProgress: Float?,
    quotaExpiresText: String?,
    refreshNotice: String?,
    connectGlyph: Painter,
    activeFeatureText: String?,
    sessionStats: SessionStatsUiState?,
    trafficMini: TrafficMiniUiState?,
    onTrafficClick: () -> Unit,
    appUpdateState: AppUpdateUiState?,
    appUpdateStrings: AppUpdateStrings,
    batteryOptimizationExempt: Boolean?,
    onReliabilityClick: () -> Unit,
    onAppUpdatePrimaryClick: () -> Unit,
    onAppUpdateCancelClick: () -> Unit,
    speedTestStates: Map<String, SpeedTestRowState>,
    speedTestSizeBytes: Long,
    speedTestSizeChoices: List<Pair<Long, String>>,
    onSpeedTestSizeChange: (Long) -> Unit,
    onStartSpeedTest: (String) -> Unit,
    onConnectClick: () -> Unit,
    onSelectEndpoint: (String) -> Unit,
    onOpenSubscriptionSettings: () -> Unit,
    onRefreshSubscription: () -> Unit,
    onSettingsClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = plexusSemanticColors()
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
    val heroStatus = when (snapshot.phase) {
        ConnectionPhase.Connected -> strings.connected
        ConnectionPhase.Degraded -> strings.degraded
        ConnectionPhase.Connecting, ConnectionPhase.Reconnecting, ConnectionPhase.Selecting -> strings.connectingTo
        ConnectionPhase.Error -> strings.connectionFailed
        else -> strings.disconnected
    }
    val heroDetail = when (snapshot.phase) {
        ConnectionPhase.Connecting, ConnectionPhase.Reconnecting, ConnectionPhase.Selecting -> ""
        else -> snapshot.detail.orEmpty()
    }
    val connectEnabled = selectedEndpoint != null && selectedEndpoint.protocol != TransportProtocol.Unsupported
    var speedTestTarget by remember { mutableStateOf<String?>(null) }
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
                Text(
                    text = strings.appName,
                    modifier = Modifier
                        .weight(1f),
                    color = colors.textPrimary,
                    fontSize = PlexusTypography.Title.fontSize,
                    lineHeight = PlexusTypography.Title.lineHeight,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                IconButton(onClick = onSettingsClick) {
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = strings.settings,
                        tint = colors.textPrimary,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp),
                contentAlignment = Alignment.BottomCenter,
            ) {
                if (appUpdateState != null) {
                    AppUpdateCard(
                        state = appUpdateState,
                        strings = appUpdateStrings,
                        onPrimaryClick = onAppUpdatePrimaryClick,
                        onCancelClick = onAppUpdateCancelClick,
                    )
                }
            }
            ConnectButton(
                phase = snapshot.phase,
                label = buttonLabel,
                accessibilityLabel = "$heroStatus. $buttonLabel",
                glyph = connectGlyph,
                onClick = onConnectClick,
                enabled = connectEnabled,
                showLabel = false,
                modifier = Modifier.padding(top = 22.dp),
            )
            Row(
                modifier = Modifier.padding(top = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                shownEndpoint?.let { endpoint ->
                    endpointCountryForTitle(endpoint.title)?.let { country ->
                        EndpointFlag(country = country)
                    }
                }
                Text(
                    text = if (shownEndpoint != null) heroStatus else strings.noSubscription,
                    color = colors.textMuted,
                    fontSize = PlexusTypography.BodySmall.fontSize,
                    lineHeight = PlexusTypography.BodySmall.lineHeight,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = heroDetail,
                modifier = Modifier
                    .padding(top = 4.dp)
                    .heightIn(min = 18.dp),
                color = colors.textMuted,
                fontSize = PlexusTypography.Caption.fontSize,
                lineHeight = PlexusTypography.Caption.lineHeight,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box(
                modifier = Modifier
                    .height(33.dp)
                    .padding(top = 10.dp),
                contentAlignment = Alignment.TopCenter,
            ) {
                if (!activeFeatureText.isNullOrBlank()) {
                    Surface(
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
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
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
                        if (hasSubscription) {
                            IconButton(onClick = onRefreshSubscription, enabled = !refreshingSubscription) {
                                if (refreshingSubscription) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        color = colors.accentPrimary,
                                        strokeWidth = 2.dp,
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.Refresh,
                                        contentDescription = strings.refresh,
                                        tint = colors.accentPrimary,
                                    )
                                }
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
                        if (!hasSubscription) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                TextButton(onClick = onOpenSubscriptionSettings) {
                                    Text(strings.importSubscription)
                                }
                            }
                        }
                    } else {
                        endpoints.forEach { endpoint ->
                            val supported = endpoint.protocol != TransportProtocol.Unsupported
                            EndpointRow(
                                endpoint = endpoint,
                                selected = endpoint.id == selectedEndpoint?.id,
                                latencyText = endpoint.latencyMs?.let { "$it ms" } ?: strings.latencyUnknown,
                                latencyMs = endpoint.latencyMs,
                                speedTestState = speedTestStates[endpoint.id] ?: SpeedTestRowState.Idle,
                                speedTestContentDescription = strings.measureSpeed,
                                speedTestProviderLabel = strings.speedTestProviderLabel,
                                onSpeedTestClick = { speedTestTarget = endpoint.id },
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
                    if (hasSubscription) {
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            profileTitle?.let { title ->
                                Text(
                                    text = title,
                                    color = colors.textMuted,
                                    fontSize = PlexusTypography.Caption.fontSize,
                                    lineHeight = PlexusTypography.Caption.lineHeight,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = quotaText,
                                    modifier = Modifier.weight(1f),
                                    color = colors.textMuted,
                                    fontSize = PlexusTypography.Caption.fontSize,
                                    lineHeight = PlexusTypography.Caption.lineHeight,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                quotaExpiresText?.let { expires ->
                                    Text(
                                        text = expires,
                                        color = colors.textMuted,
                                        fontSize = PlexusTypography.Caption.fontSize,
                                        lineHeight = PlexusTypography.Caption.lineHeight,
                                        maxLines = 1,
                                    )
                                }
                            }
                            quotaProgress?.let { progress ->
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(5.dp)
                                        .background(colors.border, RoundedCornerShape(3.dp)),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(progress.coerceIn(0f, 1f))
                                            .height(5.dp)
                                            .background(colors.accentPrimary, RoundedCornerShape(3.dp)),
                                    )
                                }
                            }
                        }
                    }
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
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(PlexusRadius.Control))
                        .clickable(onClick = onReliabilityClick),
                    shape = RoundedCornerShape(PlexusRadius.Control),
                    color = colors.surface,
                    border = BorderStroke(1.dp, colors.border),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(
                                    when (batteryOptimizationExempt) {
                                        true -> colors.accentBrand
                                        false -> colors.warning
                                        null -> colors.textMuted
                                    },
                                    CircleShape,
                                ),
                        )
                        Text(
                            text = when (batteryOptimizationExempt) {
                                true -> strings.reliabilityBannerOk
                                false -> strings.reliabilityBannerLimited
                                null -> strings.reliabilityTitle
                            },
                            modifier = Modifier.weight(1f),
                            color = colors.textMuted,
                            fontSize = PlexusTypography.Caption.fontSize,
                            lineHeight = PlexusTypography.Caption.lineHeight,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = strings.reliabilityTitle,
                            tint = colors.textMuted,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
            if (trafficMini != null) {
                val mini = trafficMini
                TrafficMiniCard(
                    title = mini.title,
                    scaleText = mini.scaleText,
                    proxyText = mini.proxyText,
                    bypassText = mini.bypassText,
                    emptyText = mini.emptyText,
                    proxyLabel = mini.proxyLabel,
                    bypassLabel = mini.bypassLabel,
                    bars = mini.bars,
                    onClick = onTrafficClick,
                    modifier = Modifier.padding(bottom = 24.dp),
                )
            }
            if (appUpdateState != null) {
                AppUpdateCard(
                    state = appUpdateState,
                    strings = appUpdateStrings,
                    onPrimaryClick = onAppUpdatePrimaryClick,
                    onCancelClick = onAppUpdateCancelClick,
                    modifier = Modifier.padding(bottom = 24.dp),
                )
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
            if (sessionStats != null) {
                Spacer(modifier = Modifier.height(96.dp))
            }
        }
        if (sessionStats != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .safeDrawingPadding()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 12.dp)
                    .widthIn(max = 480.dp)
                    .fillMaxWidth(),
            ) {
                SessionStatsCard(
                    state = sessionStats,
                    uptimeLabel = strings.sessionUptimeLabel,
                    downloadLabel = strings.sessionDownloadLabel,
                    uploadLabel = strings.sessionUploadLabel,
                )
            }
        }
    }
    speedTestTarget?.let { targetId ->
        val endpoint = endpoints.firstOrNull { it.id == targetId }
        if (endpoint != null) {
            val activeHere = snapshot.endpointId == targetId &&
                (snapshot.phase == ConnectionPhase.Connected || snapshot.phase == ConnectionPhase.Degraded)
            SpeedTestDialog(
                title = strings.speedTestTitle,
                body = if (activeHere) strings.speedTestBodyActive else strings.speedTestBodyConnect,
                startLabel = strings.speedTestStart,
                cancelLabel = strings.close,
                sizeLabel = strings.speedTestSizeLabel,
                sizeLessLabel = strings.speedTestSizeLess,
                sizeAccurateLabel = strings.speedTestSizeAccurate,
                sizeChoices = speedTestSizeChoices,
                selectedSize = speedTestSizeBytes,
                onSelectSize = onSpeedTestSizeChange,
                onStart = {
                    speedTestTarget = null
                    onStartSpeedTest(targetId)
                },
                onDismiss = { speedTestTarget = null },
            )
        }
    }
}
