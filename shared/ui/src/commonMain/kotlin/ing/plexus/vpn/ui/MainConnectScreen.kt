package ing.plexus.vpn.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PlayArrow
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ing.plexus.design.PlexusRadius
import ing.plexus.design.PlexusSemanticColors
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
    quickSwitchEndpoints: List<Endpoint> = emptyList(),
    selectedEndpointId: String?,
    automaticFastestEuSelected: Boolean,
    automaticFastestEuTargetId: String?,
    hasSubscription: Boolean,
    refreshingSubscription: Boolean,
    profileTitle: String?,
    quotaText: String?,
    quotaProgress: Float?,
    quotaExpiresText: String?,
    trafficAxisLabels: List<String>? = null,
    refreshNotice: String?,
    onRefreshNoticeDismiss: () -> Unit = {},
    connectGlyph: Painter,
    activeFeatureText: String?,
    onActiveFeatureClick: () -> Unit = {},
    sessionStats: SessionStatsUiState?,
    trafficMini: TrafficMiniUiState?,
    onTrafficClick: () -> Unit,
    appUpdateState: AppUpdateUiState?,
    appUpdateStrings: AppUpdateStrings,
    batteryOptimizationExempt: Boolean?,
    onReliabilityClick: () -> Unit,
    alwaysOnHintVisible: Boolean = false,
    onAlwaysOnHintClick: () -> Unit = {},
    onAlwaysOnHintDismiss: () -> Unit = {},
    onAppUpdatePrimaryClick: () -> Unit,
    onAppUpdateCancelClick: () -> Unit,
    speedTestStates: Map<String, SpeedTestRowState>,
    speedTestSizeBytes: Long,
    speedTestSizeChoices: List<Pair<Long, String>>,
    onSpeedTestSizeChange: (Long) -> Unit,
    onStartSpeedTest: (String) -> Unit,
    onConnectClick: () -> Unit,
    pausedUntilText: String?,
    onPauseClick: () -> Unit,
    onSelectEndpoint: (String) -> Unit,
    onOpenSubscriptionSettings: () -> Unit,
    onRefreshSubscription: () -> Unit,
    onSettingsClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = plexusSemanticColors()
    val effectiveSelectedEndpointId = if (automaticFastestEuSelected) {
        automaticFastestEuTargetId
    } else {
        selectedEndpointId
    }
    val selectedEndpoint = endpoints.firstOrNull { it.id == effectiveSelectedEndpointId } ?: endpoints.firstOrNull()
    val fastestEuTarget = endpoints.firstOrNull { it.id == automaticFastestEuTargetId }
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
    val tunnelActive = when (snapshot.phase) {
        ConnectionPhase.Connected,
        ConnectionPhase.Connecting,
        ConnectionPhase.Degraded,
        ConnectionPhase.Reconnecting,
        ConnectionPhase.Selecting,
        -> true
        else -> false
    }
    val paused = !tunnelActive && pausedUntilText != null
    val buttonLabel = when {
        paused -> strings.resume
        snapshot.phase == ConnectionPhase.Connected || snapshot.phase == ConnectionPhase.Degraded -> strings.stop
        snapshot.phase == ConnectionPhase.Connecting || snapshot.phase == ConnectionPhase.Reconnecting ||
            snapshot.phase == ConnectionPhase.Selecting -> strings.connecting
        else -> strings.connect
    }
    val heroStatus = when {
        paused -> strings.paused
        snapshot.phase == ConnectionPhase.Connected -> strings.connected
        snapshot.phase == ConnectionPhase.Degraded -> strings.degraded
        snapshot.phase == ConnectionPhase.Connecting || snapshot.phase == ConnectionPhase.Reconnecting ||
            snapshot.phase == ConnectionPhase.Selecting -> strings.connectingTo
        snapshot.phase == ConnectionPhase.Error -> strings.connectionFailed
        else -> strings.disconnected
    }
    val heroDetail = when {
        paused -> pausedUntilText.orEmpty()
        snapshot.phase == ConnectionPhase.Connecting || snapshot.phase == ConnectionPhase.Reconnecting ||
            snapshot.phase == ConnectionPhase.Selecting -> ""
        else -> snapshot.detail.orEmpty()
    }
    val connectEnabled = selectedEndpoint != null && selectedEndpoint.protocol != TransportProtocol.Unsupported
    var speedTestTarget by remember { mutableStateOf<String?>(null) }
    var endpointPickerVisible by remember { mutableStateOf(false) }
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
                .fillMaxHeight()
                .padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (sessionStats != null) {
                    SessionStatsInline(
                        state = sessionStats,
                        uptimeLabel = strings.sessionUptimeLabel,
                        downloadLabel = strings.sessionDownloadLabel,
                        uploadLabel = strings.sessionUploadLabel,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(modifier = Modifier.weight(1f))
                }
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
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 22.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(modifier = Modifier.weight(1f))
                Spacer(modifier = Modifier.width(52.dp))
                ConnectButton(
                    phase = snapshot.phase,
                    label = buttonLabel,
                    accessibilityLabel = "$heroStatus. $buttonLabel",
                    glyph = connectGlyph,
                    onClick = onConnectClick,
                    enabled = connectEnabled,
                    showLabel = false,
                )
                Spacer(modifier = Modifier.width(12.dp))
                Box(
                    modifier = Modifier.size(40.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        paused -> PauseIconButton(
                            onClick = onConnectClick,
                            contentDescription = strings.resume,
                            colors = colors,
                            resume = true,
                        )
                        snapshot.phase == ConnectionPhase.Connected || snapshot.phase == ConnectionPhase.Degraded ->
                            PauseIconButton(
                                onClick = onPauseClick,
                                contentDescription = strings.pause,
                                colors = colors,
                                resume = false,
                            )
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
            }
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
            Spacer(modifier = Modifier.height(44.dp))
            // The refresh-failure popup floats in this wrapper right above the
            // endpoints card, covering the active-feature pill zone. It is an
            // overlay, so the fixed layout never shifts when it appears.
            Box(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .height(33.dp)
                    .padding(top = 10.dp)
                    .fillMaxWidth(),
                contentAlignment = Alignment.TopCenter,
            ) {
                // The active-feature pill and the background-work pill share
                // this zone side by side — both are compact status+entry
                // chips of the same visual rank, so they split the width
                // evenly like the quick-switch row below does.
                val hasFeaturePill = !activeFeatureText.isNullOrBlank()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (hasFeaturePill) {
                        Surface(
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(PlexusRadius.Pill),
                            color = colors.surfaceRaised,
                            border = BorderStroke(1.dp, colors.accentBrand.copy(alpha = 0.55f)),
                            onClick = onActiveFeatureClick,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .background(colors.accentBrand, CircleShape),
                                )
                                Text(
                                    text = activeFeatureText.orEmpty(),
                                    modifier = Modifier.padding(start = 6.dp),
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
                        modifier = if (hasFeaturePill) Modifier.weight(1f) else Modifier,
                        shape = RoundedCornerShape(PlexusRadius.Pill),
                        color = colors.surfaceRaised,
                        border = BorderStroke(1.dp, colors.border),
                        onClick = onReliabilityClick,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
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
                                modifier = Modifier.padding(start = 6.dp),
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
            }

            // Spacer matching the card's top padding, so the popup bottom
            // lands exactly on the card's top edge.
            Spacer(modifier = Modifier.height(14.dp))
                }

            if (!refreshNotice.isNullOrBlank()) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 7.dp)
                        .fillMaxWidth(),
                    shape = RoundedCornerShape(PlexusRadius.Control),
                    color = colors.surfaceRaised,
                    border = BorderStroke(1.dp, colors.warning.copy(alpha = 0.6f)),
                    shadowElevation = 8.dp,
                ) {
                    Row(
                        modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = refreshNotice,
                            modifier = Modifier.weight(1f),
                            color = colors.warning,
                            fontSize = PlexusTypography.Caption.fontSize,
                            lineHeight = PlexusTypography.Caption.lineHeight,
                        )
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = strings.close,
                            modifier = Modifier
                                .clip(RoundedCornerShape(PlexusRadius.Pill))
                                .clickable(onClick = onRefreshNoticeDismiss)
                                .padding(8.dp)
                                .size(16.dp),
                            tint = colors.textMuted,
                        )
                    }
                }
            }
            }

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 14.dp),
                shape = RoundedCornerShape(PlexusRadius.Card),
                color = colors.surface,
                border = BorderStroke(1.dp, colors.border),
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                    if (endpoints.isEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = strings.noEndpointsYet,
                                modifier = Modifier.weight(1f),
                                color = colors.textMuted,
                                fontSize = PlexusTypography.Caption.fontSize,
                                lineHeight = PlexusTypography.Caption.lineHeight,
                            )
                            if (!hasSubscription) {
                                TextButton(onClick = onOpenSubscriptionSettings) {
                                    Text(strings.importSubscription)
                                }
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = strings.endpointsTitle,
                                modifier = Modifier.weight(1f),
                                color = colors.textMuted,
                                fontSize = PlexusTypography.Caption.fontSize,
                                lineHeight = PlexusTypography.Caption.lineHeight,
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
                        // Compact selector: the main screen shows only the active
                        // choice, the full inventory lives in the picker dialog —
                        // a growing multi-exit list must never outgrow the screen.
                        val selectorEndpoint = selectedEndpoint
                        val selectorShape = RoundedCornerShape(12.dp)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp)
                                .clip(selectorShape)
                                .background(
                                    Brush.horizontalGradient(
                                        listOf(
                                            colors.accentBrand.copy(alpha = 0.12f),
                                            Color.Transparent,
                                        ),
                                    ),
                                )
                                .border(1.dp, colors.accentBrand.copy(alpha = 0.35f), selectorShape)
                                .clickable { endpointPickerVisible = true }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (automaticFastestEuSelected) {
                                SpeedometerGlyph(
                                    tint = colors.accentBrand,
                                    needlePosition = 0.72f,
                                )
                            } else {
                                selectorEndpoint?.let { endpoint ->
                                    endpointCountryForTitle(endpoint.title)?.let { country ->
                                        EndpointFlag(country = country, width = 30.dp, height = 20.dp)
                                    }
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (automaticFastestEuSelected) {
                                        strings.endpointFastestEu
                                    } else {
                                        selectorEndpoint?.title ?: strings.noEndpointsYet
                                    },
                                    color = colors.textPrimary,
                                    fontSize = PlexusTypography.BodySmall.fontSize,
                                    lineHeight = PlexusTypography.BodySmall.lineHeight,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (automaticFastestEuSelected && fastestEuTarget != null) {
                                    Text(
                                        text = fastestEuTarget.title,
                                        color = colors.textMuted,
                                        fontSize = PlexusTypography.Caption.fontSize,
                                        lineHeight = PlexusTypography.Caption.lineHeight,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Text(
                                text = selectorEndpoint?.latencyMs?.let { "$it ms" } ?: strings.latencyUnknown,
                                color = colors.textPrimary,
                                fontSize = PlexusTypography.Caption.fontSize,
                                lineHeight = PlexusTypography.Caption.lineHeight,
                                fontWeight = FontWeight.Medium,
                            )
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowDown,
                                contentDescription = strings.endpointsTitle,
                                tint = colors.accentBrand,
                            )
                        }
                        }
                        if (quickSwitchEndpoints.isNotEmpty()) {
                            Text(
                                text = strings.endpointsFrequentlyUsed,
                                modifier = Modifier.padding(start = 2.dp, top = 8.dp, bottom = 5.dp),
                                color = colors.textMuted,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                quickSwitchEndpoints.forEach { endpoint ->
                                    QuickEndpointButton(
                                        endpoint = endpoint,
                                        modifier = Modifier.weight(1f),
                                        onClick = { onSelectEndpoint(endpoint.id) },
                                    )
                                }
                                if (quickSwitchEndpoints.size == 1) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(18.dp))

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
                    modifier = Modifier.padding(bottom = 16.dp),
                    profileTitle = profileTitle.takeIf { hasSubscription },
                    quotaText = quotaText?.takeIf { hasSubscription },
                    axisLabels = trafficAxisLabels ?: listOf("-24 h", "-18 h", "-12 h", "-6 h", "0"),
                    quotaProgress = quotaProgress.takeIf { hasSubscription },
                    quotaExpiresText = quotaExpiresText.takeIf { hasSubscription },
                    coverVisible = alwaysOnHintVisible,
                    coverContent = {
                        AlwaysOnHintSurface(
                            strings = strings,
                            colors = colors,
                            shape = RoundedCornerShape(
                                topStart = PlexusRadius.Card,
                                topEnd = PlexusRadius.Card,
                            ),
                            onClick = onAlwaysOnHintClick,
                            onDismiss = onAlwaysOnHintDismiss,
                            modifier = Modifier.fillMaxSize(),
                        )
                    },
                )
            }
            Spacer(modifier = Modifier.weight(1f))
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
        // Fallback placement only for the no-traffic-data case, where the mini
        // card (the hint's regular host) is absent from the screen.
        if (trafficMini == null) {
            AnimatedVisibility(
                visible = alwaysOnHintVisible,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .safeDrawingPadding()
                    .widthIn(max = 480.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
                exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
            ) {
                AlwaysOnHintSurface(
                    strings = strings,
                    colors = colors,
                    shape = RoundedCornerShape(PlexusRadius.Control),
                    onClick = onAlwaysOnHintClick,
                    onDismiss = onAlwaysOnHintDismiss,
                )
            }
        }
    }
    if (endpointPickerVisible) {
        EndpointPickerDialog(
            title = strings.endpointsTitle,
            closeLabel = strings.close,
            fastestEuLabel = strings.endpointFastestEu,
            fastestEuSelected = automaticFastestEuSelected,
            fastestEuTarget = fastestEuTarget,
            endpoints = endpoints,
            selectedEndpointId = selectedEndpoint?.id,
            speedTestStates = speedTestStates,
            speedTestContentDescription = strings.measureSpeed,
            speedTestProviderLabel = strings.speedTestProviderLabel,
            speedTestFailedLabel = strings.speedTestFailedLabel,
            latencyUnknown = strings.latencyUnknown,
            onSelectEndpoint = { endpointId ->
                endpointPickerVisible = false
                onSelectEndpoint(endpointId)
            },
            onSpeedTestClick = { endpointId ->
                speedTestTarget = endpointId
            },
            onDismiss = { endpointPickerVisible = false },
        )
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

@Composable
private fun QuickEndpointButton(
    endpoint: Endpoint,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = plexusSemanticColors()
    Surface(
        modifier = modifier.clip(RoundedCornerShape(PlexusRadius.Control)),
        shape = RoundedCornerShape(PlexusRadius.Control),
        color = colors.surfaceRaised,
        border = BorderStroke(1.dp, colors.border),
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            endpointCountryForTitle(endpoint.title)?.let { country ->
                EndpointFlag(country = country)
            }
            Text(
                text = endpoint.title,
                modifier = Modifier.weight(1f),
                color = colors.textPrimary,
                fontSize = PlexusTypography.Caption.fontSize,
                lineHeight = PlexusTypography.Caption.lineHeight,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            endpoint.latencyMs?.let { latency ->
                Text(
                    text = "$latency",
                    color = if (latency >= 100) colors.warning else colors.accentBrand,
                    fontSize = PlexusTypography.Caption.fontSize,
                    lineHeight = PlexusTypography.Caption.lineHeight,
                )
            }
        }
    }
}

@Composable
private fun AlwaysOnHintSurface(
    strings: ConnectScreenStrings,
    colors: PlexusSemanticColors,
    shape: androidx.compose.ui.graphics.Shape,
    onClick: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(onClick = onClick),
        shape = shape,
        color = colors.surface,
        border = BorderStroke(1.dp, colors.warning.copy(alpha = 0.7f)),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = strings.alwaysOnHintTitle,
                    color = colors.warning,
                    fontSize = PlexusTypography.Caption.fontSize,
                    lineHeight = PlexusTypography.Caption.lineHeight,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = strings.alwaysOnHintBody,
                    modifier = Modifier.padding(top = 2.dp),
                    color = colors.textMuted,
                    fontSize = PlexusTypography.Caption.fontSize,
                    lineHeight = PlexusTypography.Caption.lineHeight,
                )
                Text(
                    text = strings.alwaysOnHintAction,
                    modifier = Modifier.padding(top = 4.dp),
                    color = colors.accentBrand,
                    fontSize = PlexusTypography.Caption.fontSize,
                    lineHeight = PlexusTypography.Caption.lineHeight,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = strings.alwaysOnHintDismiss,
                    tint = colors.textMuted,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

@Composable
private fun PauseIconButton(
    onClick: () -> Unit,
    contentDescription: String,
    colors: PlexusSemanticColors,
    resume: Boolean,
) {
    Surface(
        shape = RoundedCornerShape(PlexusRadius.Popover),
        color = colors.surfaceRaised,
        border = BorderStroke(1.dp, colors.accentBrand.copy(alpha = 0.55f)),
    ) {
        IconButton(onClick = onClick, modifier = Modifier.size(40.dp)) {
            if (resume) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = contentDescription,
                    tint = colors.accentPrimary,
                )
            } else {
                PauseGlyph(tint = colors.accentPrimary)
            }
        }
    }
}

@Composable
private fun PauseGlyph(tint: Color) {
    Canvas(modifier = Modifier.size(20.dp)) {
        val barWidth = size.width * 0.24f
        val barHeight = size.height * 0.82f
        val gap = size.width * 0.16f
        val left = (size.width - barWidth * 2 - gap) / 2f
        val top = (size.height - barHeight) / 2f
        val corner = CornerRadius(barWidth * 0.4f)
        drawRoundRect(
            color = tint,
            topLeft = Offset(left, top),
            size = Size(barWidth, barHeight),
            cornerRadius = corner,
        )
        drawRoundRect(
            color = tint,
            topLeft = Offset(left + barWidth + gap, top),
            size = Size(barWidth, barHeight),
            cornerRadius = corner,
        )
    }
}
