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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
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
import ing.plexus.vpn.core.control.TransportFailoverPolicy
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
    splitPill: SplitTunnelPillState,
    onSplitPillClick: () -> Unit = {},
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
    showConnectionRoute: Boolean = false,
    activeRouteEndpoint: Endpoint? = null,
    activeRouteLatencyMs: Long? = null,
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
        // Client-side failures (consent denied, no endpoints) never reach the
        // service snapshot — they surface only through errorMessage.
        else -> snapshot.detail.orEmpty().ifBlank { errorMessage.orEmpty() }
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
            // Vertical balance: the leftover screen height is split between
            // the spacer above the hero and the flexible notification zone
            // below it, so the connect button rests in the optical center of
            // the upper area while the pill and the cards anchor to the
            // bottom — instead of the whole composition packing to the top
            // with dead space underneath the traffic chart.
            Spacer(modifier = Modifier.weight(1f))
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
            if (showConnectionRoute && activeRouteEndpoint != null && snapshot.endpointId != null) {
                ConnectionRouteCaption(
                    endpoint = activeRouteEndpoint,
                    latencyMs = activeRouteLatencyMs,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            // Flexible gap between the hero and the content below — the second
            // half of the vertical balance split (see the spacer above the
            // hero). It never collapses below its old fixed height, so the
            // refresh-failure notice still floats INSIDE it bottom-aligned
            // without shifting the interface or covering the split pill.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .heightIn(min = 44.dp),
                contentAlignment = Alignment.BottomCenter,
            ) {
                if (!refreshNotice.isNullOrBlank()) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth(),
                        shape = RoundedCornerShape(PlexusRadius.Control),
                        color = colors.surfaceRaised,
                        border = BorderStroke(1.dp, colors.warning.copy(alpha = 0.6f)),
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = refreshNotice,
                                modifier = Modifier.weight(1f),
                                color = colors.warning,
                                fontSize = PlexusTypography.Caption.fontSize,
                                lineHeight = PlexusTypography.Caption.lineHeight,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = strings.close,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(PlexusRadius.Pill))
                                    .clickable(onClick = onRefreshNoticeDismiss)
                                    .padding(6.dp)
                                    .size(16.dp),
                                tint = colors.textMuted,
                            )
                        }
                    }
                }
            }
            Box(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    // Inter-module rhythm: the visual gap between the refresh
                    // notice above and the split pill equals the spacer below
                    // the pill and the endpoint card's bottom padding (14dp).
                    .padding(top = 14.dp)
                    .fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Condition notifications live ABOVE the split pill as plain
                // dot+text lines — no pill chrome: they belong to the
                // notification family (persistent type — they stay while the
                // underlying condition holds), not to the status-pill family.
                // The background-work warning appears only while battery
                // optimization actually restricts background operation.
                val hasFeatureNotice = !activeFeatureText.isNullOrBlank()
                val showReliabilityNotice = batteryOptimizationExempt == false
                if (hasFeatureNotice || showReliabilityNotice) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (hasFeatureNotice) {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(PlexusRadius.Small))
                                    .clickable(onClick = onActiveFeatureClick)
                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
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
                        if (showReliabilityNotice) {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(PlexusRadius.Small))
                                    .clickable(onClick = onReliabilityClick)
                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .background(colors.warning, CircleShape),
                                )
                                Text(
                                    text = strings.reliabilityBannerLimited,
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
                // The always-visible split-tunnel pill stretches to the card
                // width below it: each contour segment centers in its half.
                SplitTunnelPill(
                    state = splitPill,
                    onClick = onSplitPillClick,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // Spacer matching the card's top padding, so the popup bottom
            // lands exactly on the card's top edge.
            Spacer(modifier = Modifier.height(14.dp))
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
                Column(modifier = Modifier.padding(vertical = 10.dp)) {
                    if (endpoints.isEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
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
                        // Selector row: the active endpoint box takes the width,
                        // the subscription refresh lives in its own square button
                        // beside it — the card needs no separate title row.
                        val selectorEndpoint = selectedEndpoint
                        val selectorShape = RoundedCornerShape(12.dp)
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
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
                                    .padding(horizontal = 14.dp, vertical = 11.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    if (automaticFastestEuSelected) {
                                        val fastestCountry = fastestEuTarget?.let { endpointCountryForTitle(it.title) }
                                        if (fastestCountry != null) {
                                            EndpointFlag(country = fastestCountry, width = 30.dp, height = 20.dp)
                                        } else {
                                            SpeedometerGlyph(
                                                tint = colors.accentBrand,
                                                needlePosition = 0.72f,
                                            )
                                        }
                                    } else {
                                        selectorEndpoint?.let { endpoint ->
                                            endpointCountryForTitle(endpoint.title)?.let { country ->
                                                EndpointFlag(country = country, width = 30.dp, height = 20.dp)
                                            }
                                        }
                                    }
                                    // Always a single line: in fastest mode the
                                    // concrete target joins the mode label inline,
                                    // so the row height never depends on the
                                    // selection (a second line used to push the
                                    // cards below down whenever fastest won).
                                    // The title cluster owns the flexible share:
                                    // inside it the caption takes only what it
                                    // needs (fill=false, still ellipsis-capped),
                                    // so the fastest badge stays glued to the city
                                    // name instead of drifting onto the ping.
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = if (automaticFastestEuSelected) {
                                                fastestEuTarget?.title ?: strings.endpointFastestEu
                                            } else {
                                                selectorEndpoint?.title ?: strings.noEndpointsYet
                                            },
                                            modifier = Modifier.weight(1f, fill = false),
                                            color = colors.textPrimary,
                                            fontSize = PlexusTypography.BodySmall.fontSize,
                                            lineHeight = PlexusTypography.BodySmall.lineHeight,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (automaticFastestEuSelected && fastestEuTarget != null) {
                                            FastestEuBadge()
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
                            if (hasSubscription) {
                                // Fastest-server shortcut in the refresh button's
                                // former seat: one tap selects the automatic EU
                                // mode (the subscription refresh itself moved
                                // into the picker dialog). The bolt carries the
                                // active state — lit container while the
                                // automatic mode owns the selection.
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(selectorShape)
                                        .background(
                                            if (automaticFastestEuSelected) {
                                                colors.accentBrand.copy(alpha = 0.14f)
                                            } else {
                                                colors.surfaceRaised
                                            },
                                        )
                                        .border(
                                            1.dp,
                                            if (automaticFastestEuSelected) {
                                                colors.accentBrand.copy(alpha = 0.4f)
                                            } else {
                                                colors.border
                                            },
                                            selectorShape,
                                        )
                                        .clickable {
                                            onSelectEndpoint(TransportFailoverPolicy.AutomaticFastestEuEndpointId)
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = FastestZapIcon,
                                        contentDescription = strings.endpointFastestEu,
                                        modifier = Modifier.size(18.dp),
                                        tint = colors.accentBrand,
                                    )
                                    // Tiny EU corner caption: the bolt alone
                                    // reads as generic "fast", the caption
                                    // pins it to the automatic EU mode like
                                    // the badge inside the selector does.
                                    Text(
                                        text = "EU",
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .padding(end = 5.dp, bottom = 4.dp),
                                        color = colors.accentBrand,
                                        fontSize = 7.sp,
                                        lineHeight = 8.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }
                        if (quickSwitchEndpoints.isNotEmpty()) {
                            // Flat scrolling rail of quick chips: natural-width
                            // chips instead of the cramped weighted row, with
                            // card-colored edge fades hinting the overflow.
                            // The scroll is circular per the owner mockup: once
                            // the chips overflow the width they loop endlessly
                            // instead of dead-ending at the last server. The
                            // loop engages only after overflow is proven with a
                            // single cycle — a rail that fits stays still
                            // instead of showing duplicated chips.
                            Box(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                                val chipCount = quickSwitchEndpoints.size
                                if (chipCount in 1..RailMaxFillChips) {
                                    // Few enough chips to divide the width
                                    // evenly: no scroll at all, every chip
                                    // stretches to its equal share so the
                                    // rail never shows dead space — a single
                                    // server fills the whole width.
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        quickSwitchEndpoints.forEach { endpoint ->
                                            QuickEndpointButton(
                                                endpoint = endpoint,
                                                selected = endpoint.id == effectiveSelectedEndpointId,
                                                onClick = { onSelectEndpoint(endpoint.id) },
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                    }
                                    return@Box
                                }
                                val railState = rememberLazyListState()
                                var railLoops by remember { mutableStateOf(false) }
                                val railCycles = if (railLoops) RailLoopCycles else 1
                                if (!railLoops) {
                                    LaunchedEffect(chipCount) {
                                        snapshotFlow { railState.canScrollForward }.first { it }
                                        railLoops = true
                                    }
                                } else {
                                    // Jump into the middle cycle only after the
                                    // looped item count is composed — identical
                                    // cycles make the jump invisible.
                                    LaunchedEffect(Unit) {
                                        railState.scrollToItem(chipCount * (RailLoopCycles / 2))
                                    }
                                }
                                LazyRow(
                                    state = railState,
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    // The resting inset mirrors the card's
                                    // padding, but as content padding — chips
                                    // scroll edge-to-edge under the fades.
                                    contentPadding = PaddingValues(horizontal = 12.dp),
                                ) {
                                    items(
                                        count = chipCount * railCycles,
                                        key = { index ->
                                            quickSwitchEndpoints[index % chipCount].id + "@" + (index / chipCount)
                                        },
                                    ) { index ->
                                        val endpoint = quickSwitchEndpoints[index % chipCount]
                                        QuickEndpointButton(
                                            endpoint = endpoint,
                                            selected = endpoint.id == effectiveSelectedEndpointId,
                                            onClick = { onSelectEndpoint(endpoint.id) },
                                        )
                                    }
                                }
                                if (railState.canScrollBackward) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.CenterStart)
                                            .width(20.dp)
                                            .height(40.dp)
                                            .background(
                                                Brush.horizontalGradient(
                                                    listOf(colors.surface, Color.Transparent),
                                                ),
                                            ),
                                    )
                                }
                                if (railState.canScrollForward) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.CenterEnd)
                                            .width(20.dp)
                                            .height(40.dp)
                                            .background(
                                                Brush.horizontalGradient(
                                                    listOf(Color.Transparent, colors.surface),
                                                ),
                                            ),
                                    )
                                }
                            }
                        }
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
            refreshLabel = strings.refresh,
            refreshing = refreshingSubscription,
            onRefreshClick = onRefreshSubscription,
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

// Compact auto-mode tag from the owner's mockup: lightning glyph + EU,
// green-tinted — marks the fastest-EU automatic selection in the selector
// without costing the row a second line.
@Composable
private fun FastestEuBadge() {
    val colors = plexusSemanticColors()
    val shape = RoundedCornerShape(6.dp)
    Row(
        modifier = Modifier
            .clip(shape)
            .background(colors.accentBrand.copy(alpha = 0.12f))
            .border(1.dp, colors.accentBrand.copy(alpha = 0.25f), shape)
            .padding(horizontal = 5.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(
            imageVector = FastestZapIcon,
            contentDescription = null,
            modifier = Modifier.size(9.dp),
            tint = colors.accentBrand,
        )
        Text(
            text = "EU",
            color = colors.accentBrand,
            fontSize = 10.sp,
            lineHeight = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

// Quick-rail circular scroll depth: enough identical cycles that neither
// end is reachable by realistic swiping or flinging — the rail feels
// endless without a true wrap-around layout.
private const val RailLoopCycles = 100

/** Up to this many quick chips the rail divides its width evenly between
 *  them instead of scrolling — a single chip fills the whole row so no
 *  dead space ever shows. Beyond it chips go natural-width and scroll. */
private const val RailMaxFillChips = 3

// lucide "zap" lightning bolt, filled — material has no equivalent glyph.
private val FastestZapIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "FastestZap",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).path(
        fill = SolidColor(Color.Black),
    ) {
        moveTo(13f, 2f)
        lineTo(3f, 14f)
        horizontalLineToRelative(9f)
        lineToRelative(-1f, 8f)
        lineToRelative(10f, -12f)
        horizontalLineToRelative(-9f)
        lineToRelative(1f, -8f)
        close()
    }.build()
}

@Composable
private fun QuickEndpointButton(
    endpoint: Endpoint,
    selected: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = plexusSemanticColors()
    Surface(
        modifier = modifier.clip(RoundedCornerShape(PlexusRadius.Control)),
        shape = RoundedCornerShape(PlexusRadius.Control),
        color = if (selected) colors.accentBrand.copy(alpha = 0.12f) else colors.surfaceRaised,
        border = BorderStroke(
            1.dp,
            if (selected) colors.accentBrand.copy(alpha = 0.5f) else colors.border,
        ),
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            endpointCountryForTitle(endpoint.title)?.let { country ->
                EndpointFlag(country = country)
            }
            // Two-line meta: the city owns the top line, the ping moves under
            // it — the rail reads as a column of compact server cards instead
            // of a single cramped line racing the chip width.
            Column {
                Text(
                    text = endpoint.title,
                    color = colors.textPrimary,
                    fontSize = PlexusTypography.Caption.fontSize,
                    lineHeight = PlexusTypography.Caption.lineHeight,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = endpoint.latencyMs?.let { "$it ms" } ?: "—",
                    color = endpoint.latencyMs?.let { latency ->
                        if (latency >= 100) colors.warning else colors.accentBrand
                    } ?: colors.textMuted,
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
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
/** Experimental admin diagnostics: the lane the tunnel actually runs on.
 *  First line is the physical entry (host:port, entry-country flag when the
 *  subscription publishes one) pointing at the exit; the second carries the
 *  server route id, the transport shape and the reality decoy — the facts
 *  that identify exactly which lane family is alive when DPI interference
 *  is being investigated. */
@Composable
private fun ConnectionRouteCaption(
    endpoint: Endpoint,
    latencyMs: Long? = null,
    modifier: Modifier = Modifier,
) {
    val colors = plexusSemanticColors()
    val captionSize = PlexusTypography.Caption.fontSize
    val captionHeight = PlexusTypography.Caption.lineHeight
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            entryCountryFlag(endpoint.entryCountry)?.let { country ->
                EndpointFlag(country = country, width = 15.dp, height = 10.dp)
            }
            Text(
                text = endpoint.server + ":" + endpoint.port,
                color = colors.textMuted,
                fontSize = captionSize,
                lineHeight = captionHeight,
                maxLines = 1,
            )
            Text(
                text = "→",
                color = colors.textMuted,
                fontSize = captionSize,
                lineHeight = captionHeight,
            )
            endpointCountryForTitle(endpoint.title)?.let { country ->
                EndpointFlag(country = country, width = 15.dp, height = 10.dp)
            }
            Text(
                text = endpoint.title,
                color = colors.textMuted,
                fontSize = captionSize,
                lineHeight = captionHeight,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (latencyMs != null) {
                Text(
                    text = "· " + latencyMs + " ms",
                    color = colors.textMuted,
                    fontSize = captionSize,
                    lineHeight = captionHeight,
                    maxLines = 1,
                )
            }
        }
        val transportLabel = listOfNotNull(
            endpoint.security.takeIf { it.isNotBlank() },
            endpoint.transport.takeIf { it.isNotBlank() },
        ).joinToString("·")
        val detailParts = listOfNotNull(
            endpoint.routeId,
            transportLabel.takeIf { it.isNotBlank() },
            endpoint.sni?.takeIf { it.isNotBlank() },
        )
        if (detailParts.isNotEmpty()) {
            Text(
                text = detailParts.joinToString(" · "),
                color = colors.textMuted,
                fontSize = captionSize,
                lineHeight = captionHeight,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun entryCountryFlag(alpha2: String?): EndpointCountry? = when (alpha2) {
    "fi" -> EndpointCountry.Finland
    "ru" -> EndpointCountry.Russia
    "de" -> EndpointCountry.Germany
    else -> null
}
