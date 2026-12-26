package ing.plexus.vpn.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import ing.plexus.design.PlexusBrandColors
import ing.plexus.design.PlexusRadius
import ing.plexus.design.PlexusTypography
import ing.plexus.vpn.core.domain.SplitTunnelMode
import ing.plexus.vpn.platform.PlatformCapabilities

@Composable
fun SettingsScreen(
    strings: SettingsScreenStrings,
    state: VpnSettingsUiState,
    capabilities: PlatformCapabilities,
    onBack: () -> Unit,
    onThemeModeChange: (PlexusThemeMode) -> Unit,
    onLanguageChange: (PlexusLanguage) -> Unit,
    onSplitTunnelAppsEnabledChange: (Boolean) -> Unit,
    onSplitTunnelAppsModeChange: (SplitTunnelMode) -> Unit,
    onSplitTunnelDomainsEnabledChange: (Boolean) -> Unit,
    onSplitTunnelDomainsModeChange: (SplitTunnelMode) -> Unit,
    onSplitTunnelAppToggle: (SplitTunnelMode, String, Boolean) -> Unit,
    onSplitTunnelSyncEnabledChange: (Boolean) -> Unit,
    onCountryPresetChange: (Boolean) -> Unit,
    onDomainBypassChange: (Boolean) -> Unit,
    onDnsFilterEnabledChange: (Boolean) -> Unit,
    onDnsFilterAdsTrackersEnabledChange: (Boolean) -> Unit,
    onDnsFilterThreatsEnabledChange: (Boolean) -> Unit,
    dnsFilterAllowlistSaving: Boolean,
    dnsFilterAllowlistSaveError: Boolean,
    onDnsFilterAllowlistSave: (String) -> Boolean,
    countryPresetAvailable: Boolean,
    countryPresetFlag: String? = null,
    domainBypassAtoms: List<String>,
    includeDomainAtoms: List<String>,
    domainBypassSaveError: Boolean,
    onSplitTunnelDomainAdd: (String) -> Boolean,
    onSplitTunnelDomainRemove: (String) -> Unit,
    onSplitTunnelDomainSave: (SplitTunnelMode, String) -> Boolean,
    onSplitTunnelApply: () -> Unit,
    onKillSwitchEnabledChange: (Boolean) -> Unit,
    onOpenSystemVpnSettings: () -> Unit,
    onBatteryOptimizationAction: () -> Unit,
    onNightSaverEnabledChange: (Boolean) -> Unit,
    onNightSaverWindowChange: (Int, Int) -> Unit,
    onNightSaverTrafficLimitEnabledChange: (Boolean) -> Unit,
    onNightSaverAppToggle: (String, Boolean) -> Unit,
    onDiagnosticsVerboseEnabledChange: (Boolean) -> Unit,
    onAvailabilityReportingEnabledChange: (Boolean) -> Unit,
    onShowConnectionRouteChange: (Boolean) -> Unit,
    onExportDiagnostics: () -> Unit,
    onOpenTrafficStats: () -> Unit,
    feedbackState: FeedbackUiState,
    onFeedbackTextChange: (String) -> Unit,
    onFeedbackAttachDiagnosticsChange: (Boolean) -> Unit,
    onAddFeedbackScreenshots: () -> Unit,
    onRemoveFeedbackScreenshot: (String) -> Unit,
    onSendFeedback: () -> Unit,
    onFeedbackSignIn: () -> Unit,
    subscriptionState: SubscriptionSettingsUiState,
    onSubscriptionEditorVisibilityChange: (Boolean) -> Unit,
    onImportSubscription: (String) -> Unit,
    onDeleteSubscription: () -> Unit,
    onCopySubscriptionUrl: () -> Unit,
    onProvisionSubscription: () -> Unit,
    onDeleteAccount: () -> Unit,
    onSignOut: () -> Unit,
    page: SettingsPage,
    onPageChange: (SettingsPage) -> Unit,
    homeScrollState: ScrollState,
    versionText: String,
    onVersionClick: () -> Unit,
    vkturnOptInVisible: Boolean,
    vkturnOptInChecked: Boolean,
    onVkturnOptInClick: () -> Unit,
    onVersionLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (page) {
        SettingsPage.Home -> SettingsHomeScreen(
            strings = strings,
            state = state,
            capabilities = capabilities,
            onBack = onBack,
            onThemeModeChange = onThemeModeChange,
            onLanguageChange = onLanguageChange,
            onOpenSplitTunneling = { onPageChange(SettingsPage.SplitTunneling) },
            onOpenDnsFiltering = { onPageChange(SettingsPage.DnsFiltering) },
            onOpenKillSwitch = { onPageChange(SettingsPage.KillSwitch) },
            onOpenNightSaver = { onPageChange(SettingsPage.NightSaver) },
            onOpenReliability = { onPageChange(SettingsPage.Reliability) },
            onOpenSubscription = { onPageChange(SettingsPage.Subscription) },
            onOpenDiagnostics = { onPageChange(SettingsPage.Diagnostics) },
            onOpenTrafficStats = onOpenTrafficStats,
            onOpenFeedback = { onPageChange(SettingsPage.Feedback) },
            subscriptionState = subscriptionState,
            onDeleteAccount = onDeleteAccount,
            onSignOut = onSignOut,
            versionText = versionText,
            onVersionClick = onVersionClick,
            vkturnOptInVisible = vkturnOptInVisible,
            vkturnOptInChecked = vkturnOptInChecked,
            onVkturnOptInClick = onVkturnOptInClick,
            onVersionLongClick = onVersionLongClick,
            homeScrollState = homeScrollState,
            modifier = modifier,
        )
        SettingsPage.SplitTunneling -> SplitTunnelingSettingsScreen(
            strings = strings,
            state = state,
            capabilities = capabilities,
            onBack = { onPageChange(SettingsPage.Home) },
            onSplitTunnelAppsEnabledChange = onSplitTunnelAppsEnabledChange,
            onSplitTunnelAppsModeChange = onSplitTunnelAppsModeChange,
            onSplitTunnelDomainsEnabledChange = onSplitTunnelDomainsEnabledChange,
            onSplitTunnelDomainsModeChange = onSplitTunnelDomainsModeChange,
            onSplitTunnelAppToggle = onSplitTunnelAppToggle,
            onSplitTunnelSyncEnabledChange = onSplitTunnelSyncEnabledChange,
            onCountryPresetChange = onCountryPresetChange,
            onDomainBypassChange = onDomainBypassChange,
            countryPresetAvailable = countryPresetAvailable,
            countryPresetFlag = countryPresetFlag,
            domainBypassAtoms = domainBypassAtoms,
            includeDomainAtoms = includeDomainAtoms,
            domainBypassSaveError = domainBypassSaveError,
            onSplitTunnelDomainAdd = onSplitTunnelDomainAdd,
            onSplitTunnelDomainRemove = onSplitTunnelDomainRemove,
            onSplitTunnelDomainSave = onSplitTunnelDomainSave,
            onSplitTunnelApply = onSplitTunnelApply,
            modifier = modifier,
        )
        SettingsPage.DnsFiltering -> DnsFilteringSettingsScreen(
            strings = strings,
            state = state,
            onBack = { onPageChange(SettingsPage.Home) },
            onDnsFilterEnabledChange = onDnsFilterEnabledChange,
            onDnsFilterAdsTrackersEnabledChange = onDnsFilterAdsTrackersEnabledChange,
            onDnsFilterThreatsEnabledChange = onDnsFilterThreatsEnabledChange,
            allowlistSaving = dnsFilterAllowlistSaving,
            allowlistSaveError = dnsFilterAllowlistSaveError,
            onAllowlistSave = onDnsFilterAllowlistSave,
            modifier = modifier,
        )
        SettingsPage.KillSwitch -> KillSwitchSettingsScreen(
            strings = strings,
            state = state,
            capabilities = capabilities,
            onBack = { onPageChange(SettingsPage.Home) },
            onKillSwitchEnabledChange = onKillSwitchEnabledChange,
            onOpenSystemVpnSettings = onOpenSystemVpnSettings,
            modifier = modifier,
        )
        SettingsPage.NightSaver -> NightSaverSettingsScreen(
            strings = strings,
            state = state,
            onBack = { onPageChange(SettingsPage.Home) },
            onNightSaverEnabledChange = onNightSaverEnabledChange,
            onNightSaverWindowChange = onNightSaverWindowChange,
            onNightSaverTrafficLimitEnabledChange = onNightSaverTrafficLimitEnabledChange,
            onNightSaverAppToggle = onNightSaverAppToggle,
            modifier = modifier,
        )
        SettingsPage.Reliability -> ReliabilitySettingsScreen(
            strings = strings,
            state = state,
            onBack = { onPageChange(SettingsPage.Home) },
            onBatteryOptimizationAction = onBatteryOptimizationAction,
            onOpenSystemVpnSettings = onOpenSystemVpnSettings,
            modifier = modifier,
        )
        SettingsPage.Subscription -> SubscriptionSettingsRedesignScreen(
            strings = strings,
            state = subscriptionState,
            onBack = { onPageChange(SettingsPage.Home) },
            onEditorVisibilityChange = onSubscriptionEditorVisibilityChange,
            onImportSubscription = onImportSubscription,
            onDeleteSubscription = onDeleteSubscription,
            onCopySubscriptionUrl = onCopySubscriptionUrl,
            onProvisionSubscription = onProvisionSubscription,
            modifier = modifier,
        )
        SettingsPage.Diagnostics -> DiagnosticsSettingsScreen(
            strings = strings,
            state = state,
            onBack = { onPageChange(SettingsPage.Home) },
            onDiagnosticsVerboseEnabledChange = onDiagnosticsVerboseEnabledChange,
            onAvailabilityReportingEnabledChange = onAvailabilityReportingEnabledChange,
            onShowConnectionRouteChange = onShowConnectionRouteChange,
            onExportDiagnostics = onExportDiagnostics,
            modifier = modifier,
        )
        SettingsPage.Feedback -> FeedbackSettingsScreen(
            strings = strings,
            state = feedbackState,
            onBack = { onPageChange(SettingsPage.Home) },
            onTextChange = onFeedbackTextChange,
            onAttachDiagnosticsChange = onFeedbackAttachDiagnosticsChange,
            onAddScreenshots = onAddFeedbackScreenshots,
            onRemoveScreenshot = onRemoveFeedbackScreenshot,
            onSend = onSendFeedback,
            onSignIn = onFeedbackSignIn,
            modifier = modifier,
        )
    }
}

@Composable
private fun SettingsHomeScreen(
    strings: SettingsScreenStrings,
    state: VpnSettingsUiState,
    capabilities: PlatformCapabilities,
    onBack: () -> Unit,
    onThemeModeChange: (PlexusThemeMode) -> Unit,
    onLanguageChange: (PlexusLanguage) -> Unit,
    onOpenSplitTunneling: () -> Unit,
    onOpenDnsFiltering: () -> Unit,
    onOpenKillSwitch: () -> Unit,
    onOpenNightSaver: () -> Unit,
    onOpenReliability: () -> Unit,
    onOpenSubscription: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenTrafficStats: () -> Unit,
    onOpenFeedback: () -> Unit,
    subscriptionState: SubscriptionSettingsUiState,
    onDeleteAccount: () -> Unit,
    onSignOut: () -> Unit,
    versionText: String,
    onVersionClick: () -> Unit,
    vkturnOptInVisible: Boolean,
    vkturnOptInChecked: Boolean,
    onVkturnOptInClick: () -> Unit,
    onVersionLongClick: () -> Unit,
    homeScrollState: ScrollState,
    modifier: Modifier = Modifier,
) {
    SettingsScaffold(
        title = strings.title,
        backContentDescription = strings.back,
        onBack = onBack,
        modifier = modifier,
        scrollState = homeScrollState,
    ) {
        HomeSection(title = strings.subscriptionTitle, caption = strings.subscriptionCaption) {
            SubscriptionCard(
                title = if (subscriptionState.installed) {
                    subscriptionState.title ?: strings.subscriptionTitle
                } else {
                    strings.noSubscription
                },
                meta = subscriptionState.summary,
                pill = if (subscriptionState.installed) strings.subscriptionActivePill else null,
                onClick = onOpenSubscription,
            )
        }

        HomeSection(title = strings.appearanceTitle, caption = strings.appearanceCaption) {
            SegmentedChoiceRow(
                label = strings.themeTitle,
                choices = listOf(
                    PlexusThemeMode.System to strings.themeSystem,
                    PlexusThemeMode.Light to strings.themeLight,
                    PlexusThemeMode.Dark to strings.themeDark,
                ),
                selected = state.themeMode,
                onSelected = onThemeModeChange,
            )
            GridChoiceRow(
                label = strings.languageTitle,
                choices = listOf(
                    PlexusLanguage.System to strings.languageSystem,
                    PlexusLanguage.English to strings.languageEnglish,
                    PlexusLanguage.German to strings.languageGerman,
                    PlexusLanguage.Russian to strings.languageRussian,
                ),
                selected = state.language,
                onSelected = onLanguageChange,
            )
        }

        HomeSection(title = strings.vpnFeaturesTitle, caption = strings.vpnFeaturesCaption) {
            val splitSummary = when {
                !capabilities.perAppSplitTunneling -> strings.splitTunnelUnsupported
                state.splitTunnelEnabled -> strings.splitTunnelSelectedSummary
                else -> strings.disabled
            }
            IconNavigationRow(
                icon = { SplitArrowsGlyph(tint = plexusSemanticColors().accentBrand) },
                title = strings.splitTunnelTitle,
                summary = splitSummary,
                enabled = capabilities.perAppSplitTunneling,
                onClick = onOpenSplitTunneling,
            )
            if (state.dnsFilteringAvailable) {
                IconNavigationRow(
                    icon = { DnsFilterGlyph(tint = plexusSemanticColors().accentBrand) },
                    title = strings.dnsFilterTitle,
                    summary = if (state.dnsFilterEnabled) strings.enabled else strings.disabled,
                    enabled = true,
                    onClick = onOpenDnsFiltering,
                )
            }
            val killSummary = when {
                !capabilities.softKillSwitch -> strings.killSwitchUnsupported
                state.hardLockdownEnabled == true -> strings.killSwitchHomeHardOn
                state.killSwitchEnabled && state.hardLockdownEnabled == false -> strings.killSwitchHomeSoftOnly
                state.killSwitchEnabled -> strings.enabled
                else -> strings.disabled
            }
            IconNavigationRow(
                icon = { Icon(Icons.Default.Lock, contentDescription = null, tint = plexusSemanticColors().accentBrand, modifier = Modifier.size(20.dp)) },
                title = strings.killSwitchTitle,
                summary = killSummary,
                enabled = capabilities.softKillSwitch,
                onClick = onOpenKillSwitch,
            )
            IconNavigationRow(
                icon = { NightSaverGlyph(tint = plexusSemanticColors().accentBrand) },
                title = strings.nightSaverTitle,
                summary = if (state.nightSaverEnabled) strings.nightSaverHomeSummary else strings.disabled,
                enabled = true,
                onClick = onOpenNightSaver,
            )
            IconNavigationRow(
                icon = { ReliabilityGlyph(tint = plexusSemanticColors().accentBrand) },
                title = strings.reliabilityTitle,
                summary = when (state.batteryOptimizationExempt) {
                    true -> strings.reliabilityBatteryUnrestricted
                    false -> strings.reliabilityBatteryRestricted
                    null -> strings.reliabilityBatteryUnknown
                },
                enabled = true,
                onClick = onOpenReliability,
            )
            IconNavigationRow(
                icon = { TrafficGlyph(tint = plexusSemanticColors().accentBrand) },
                title = strings.trafficStatsRowTitle,
                summary = strings.trafficStatsRowSummary,
                enabled = true,
                onClick = onOpenTrafficStats,
            )
        }

        var showSignOutConfirm by remember { mutableStateOf(false) }

        HomeSection(title = strings.supportDiagnosticsTitle, caption = "") {
            IconNavigationRow(
                icon = { Icon(Icons.Default.Email, contentDescription = null, tint = plexusSemanticColors().accentBrand, modifier = Modifier.size(20.dp)) },
                title = strings.feedbackTitle,
                summary = strings.feedbackHomeSummary,
                enabled = true,
                onClick = onOpenFeedback,
            )
            IconNavigationRow(
                icon = { DiagnosticsLogGlyph(tint = plexusSemanticColors().accentBrand) },
                title = strings.diagnosticsLogTitle,
                summary = strings.diagnosticsHomeSummary,
                enabled = true,
                onClick = onOpenDiagnostics,
            )
        }

        if (vkturnOptInVisible) {
            HomeSection(title = strings.experimentalTitle, caption = strings.experimentalCaption) {
                FeatureSwitchRow(
                    title = strings.vkturnTitle,
                    checked = vkturnOptInChecked,
                    enabled = true,
                    onCheckedChange = { onVkturnOptInClick() },
                )
                Text(
                    text = strings.vkturnSummary,
                    color = plexusSemanticColors().textMuted,
                    fontSize = PlexusTypography.Caption.fontSize,
                    lineHeight = PlexusTypography.Caption.lineHeight,
                )
            }
        }

        HomeSection(title = strings.accountTitle, caption = strings.accountCaption) {
            IconNavigationRow(
                icon = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = plexusSemanticColors().accentBrand, modifier = Modifier.size(20.dp)) },
                title = strings.signOutTitle,
                summary = strings.signOutSummary,
                enabled = true,
                onClick = { showSignOutConfirm = true },
            )
            IconNavigationRow(
                icon = { Icon(Icons.Default.Delete, contentDescription = null, tint = plexusSemanticColors().error, modifier = Modifier.size(20.dp)) },
                title = strings.deleteAccountTitle,
                summary = strings.deleteAccountSummary,
                enabled = true,
                danger = true,
                onClick = onDeleteAccount,
            )
        }
        if (showSignOutConfirm) {
            PlexusAlertDialog(
                onDismissRequest = { showSignOutConfirm = false },
                title = { Text(strings.signOutConfirmTitle) },
                text = { Text(strings.signOutConfirmBody) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            showSignOutConfirm = false
                            onSignOut()
                        },
                    ) {
                        Text(strings.signOutTitle)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showSignOutConfirm = false }) {
                        Text(strings.cancel)
                    }
                },
            )
        }

        Text(
            text = versionText,
            color = plexusSemanticColors().textMuted,
            fontSize = 12.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { onVersionClick() },
                        onLongPress = { onVersionLongClick() },
                    )
                }
                .padding(top = 4.dp),
        )
    }
}

/** Section shape from the redesign mock: a small-caps header with a muted
 *  caption riding above the card, the card itself a rounded surface whose rows
 *  are separated by hairlines instead of free-floating. */
@Composable
private fun HomeSection(
    title: String,
    caption: String,
    content: @Composable () -> Unit,
) {
    val colors = plexusSemanticColors()
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 4.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                modifier = Modifier.weight(1f),
                color = colors.textMuted,
                fontSize = PlexusTypography.Label.fontSize,
                lineHeight = PlexusTypography.Label.lineHeight,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
            Text(
                text = caption,
                color = colors.textMuted.copy(alpha = 0.75f),
                fontSize = PlexusTypography.Caption.fontSize,
                lineHeight = PlexusTypography.Caption.lineHeight,
                maxLines = 1,
            )
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(PlexusRadius.Card),
            color = colors.surface,
            border = androidx.compose.foundation.BorderStroke(1.dp, colors.border),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                content()
            }
        }
    }
}

/** Theme picker as a true segmented control: one bordered track, equal-width
 *  segments, the active one tinted and outlined in the brand accent. */
@Composable
private fun <T> SegmentedChoiceRow(
    label: String,
    choices: List<Pair<T, String>>,
    selected: T,
    onSelected: (T) -> Unit,
) {
    val colors = plexusSemanticColors()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = label,
            color = colors.textPrimary,
            fontSize = PlexusTypography.BodySmall.fontSize,
            lineHeight = PlexusTypography.BodySmall.lineHeight,
            fontWeight = FontWeight.SemiBold,
        )
        Surface(
            shape = RoundedCornerShape(PlexusRadius.Control),
            color = colors.surfaceRaised,
            border = androidx.compose.foundation.BorderStroke(1.dp, colors.border),
        ) {
            Row(modifier = Modifier.fillMaxWidth().padding(3.dp)) {
                choices.forEach { (value, labelText) ->
                    val active = value == selected
                    Surface(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(PlexusRadius.Control),
                        color = if (active) colors.accentBrand.copy(alpha = 0.16f) else androidx.compose.ui.graphics.Color.Transparent,
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            if (active) colors.accentBrand.copy(alpha = 0.7f) else androidx.compose.ui.graphics.Color.Transparent,
                        ),
                    ) {
                        Box(
                            modifier = Modifier
                                .clickable { onSelected(value) }
                                .padding(vertical = 9.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = labelText,
                                color = if (active) colors.textPrimary else colors.textMuted,
                                fontSize = PlexusTypography.Caption.fontSize,
                                lineHeight = PlexusTypography.Caption.lineHeight,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Language picker as an even two-column grid, mirroring the mock's collapsed
 *  four-up grid on phone widths. */
@Composable
private fun <T> GridChoiceRow(
    label: String,
    choices: List<Pair<T, String>>,
    selected: T,
    onSelected: (T) -> Unit,
) {
    val colors = plexusSemanticColors()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = label,
            color = colors.textPrimary,
            fontSize = PlexusTypography.BodySmall.fontSize,
            lineHeight = PlexusTypography.BodySmall.lineHeight,
            fontWeight = FontWeight.SemiBold,
        )
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            choices.chunked(2).forEach { rowChoices ->
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    rowChoices.forEach { (value, labelText) ->
                        val active = value == selected
                        Surface(
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(PlexusRadius.Control),
                            color = if (active) colors.accentBrand.copy(alpha = 0.12f) else androidx.compose.ui.graphics.Color.Transparent,
                            border = androidx.compose.foundation.BorderStroke(
                                1.dp,
                                if (active) colors.accentBrand.copy(alpha = 0.7f) else colors.borderStrong,
                            ),
                        ) {
                            Box(
                                modifier = Modifier
                                    .clickable { onSelected(value) }
                                    .padding(vertical = 9.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = labelText,
                                    color = if (active) colors.textPrimary else colors.textMuted,
                                    fontSize = PlexusTypography.Caption.fontSize,
                                    lineHeight = PlexusTypography.Caption.lineHeight,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    if (rowChoices.size == 1) Box(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

/** Settings row with the mock's leading icon tile: a rounded square tinted in
 *  the accent (or the danger hue for destructive rows) carrying the glyph. */
@Composable
private fun IconNavigationRow(
    icon: @Composable () -> Unit,
    title: String,
    summary: String,
    enabled: Boolean,
    onClick: () -> Unit,
    danger: Boolean = false,
) {
    val colors = plexusSemanticColors()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(PlexusRadius.Control))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .background(
                    if (danger) colors.errorTint else colors.accentBrand.copy(alpha = 0.12f),
                    RoundedCornerShape(PlexusRadius.Control),
                ),
            contentAlignment = Alignment.Center,
        ) {
            icon()
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                color = when {
                    !enabled -> colors.textMuted
                    danger -> colors.error
                    else -> colors.textPrimary
                },
                fontSize = PlexusTypography.BodySmall.fontSize,
                lineHeight = PlexusTypography.BodySmall.lineHeight,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = summary,
                color = colors.textMuted,
                fontSize = PlexusTypography.Caption.fontSize,
                lineHeight = PlexusTypography.Caption.lineHeight,
                maxLines = 2,
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = if (enabled) colors.accentBrand else colors.textMuted,
        )
    }
}

/** The subscription card from the mock: star badge, plan title plus meta line
 *  and an "active" pill when a subscription is installed. */
@Composable
private fun SubscriptionCard(
    title: String,
    meta: String,
    pill: String?,
    onClick: () -> Unit,
) {
    val colors = plexusSemanticColors()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(PlexusRadius.Control))
            .clickable(onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .background(colors.warning.copy(alpha = 0.14f), RoundedCornerShape(PlexusRadius.Control)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Default.Star,
                contentDescription = null,
                tint = colors.warning,
                modifier = Modifier.size(21.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = title,
                color = colors.textPrimary,
                fontSize = PlexusTypography.BodySmall.fontSize,
                lineHeight = PlexusTypography.BodySmall.lineHeight,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
            if (meta.isNotBlank()) {
                Text(
                    text = meta,
                    color = colors.textMuted,
                    fontSize = PlexusTypography.Caption.fontSize,
                    lineHeight = PlexusTypography.Caption.lineHeight,
                    maxLines = 1,
                )
            }
            if (pill != null) {
                Surface(
                    shape = RoundedCornerShape(PlexusRadius.Pill),
                    color = colors.warning.copy(alpha = 0.12f),
                ) {
                    Text(
                        text = pill,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        color = colors.warning,
                        fontSize = PlexusTypography.Caption.fontSize,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }
            }
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = colors.accentBrand,
        )
    }
}
@Composable
private fun SplitTunnelingSettingsScreen(
    strings: SettingsScreenStrings,
    state: VpnSettingsUiState,
    capabilities: PlatformCapabilities,
    onBack: () -> Unit,
    onSplitTunnelAppsEnabledChange: (Boolean) -> Unit,
    onSplitTunnelAppsModeChange: (SplitTunnelMode) -> Unit,
    onSplitTunnelDomainsEnabledChange: (Boolean) -> Unit,
    onSplitTunnelDomainsModeChange: (SplitTunnelMode) -> Unit,
    onSplitTunnelAppToggle: (SplitTunnelMode, String, Boolean) -> Unit,
    onSplitTunnelSyncEnabledChange: (Boolean) -> Unit,
    onCountryPresetChange: (Boolean) -> Unit,
    onDomainBypassChange: (Boolean) -> Unit,
    countryPresetAvailable: Boolean,
    domainBypassAtoms: List<String>,
    includeDomainAtoms: List<String>,
    domainBypassSaveError: Boolean,
    onSplitTunnelDomainAdd: (String) -> Boolean,
    onSplitTunnelDomainRemove: (String) -> Unit,
    onSplitTunnelDomainSave: (SplitTunnelMode, String) -> Boolean,
    onSplitTunnelApply: () -> Unit,
    modifier: Modifier = Modifier,
    countryPresetFlag: String? = null,
) {
    var selectedTab by remember { mutableStateOf(SplitTunnelContourTab.Apps) }
    var showSystemRules by remember { mutableStateOf(false) }
    Box(modifier = Modifier.fillMaxSize()) {
        SettingsScaffold(
            title = strings.splitTunnelTitle,
            backContentDescription = strings.back,
            onBack = onBack,
            modifier = modifier,
            trailing = if (capabilities.perAppSplitTunneling) {
                {
                    SplitTunnelSyncPill(
                        enabled = state.splitTunnelSyncEnabled,
                        busy = state.splitTunnelSyncBusy,
                        labelOn = strings.splitTunnelSyncOn,
                        labelOff = strings.splitTunnelSyncOff,
                        onClick = { onSplitTunnelSyncEnabledChange(!state.splitTunnelSyncEnabled) },
                    )
                }
            } else {
                null
            },
        ) {
            if (!capabilities.perAppSplitTunneling) {
                SettingsSection(title = null) {
                    SettingsCaption(text = strings.splitTunnelUnsupported)
                }
                return@SettingsScaffold
            }
            SplitTunnelContourTabs(
                selected = selectedTab,
                appsActive = state.splitTunnelAppsEnabled,
                domainsActive = state.splitTunnelDomainsEnabled,
                appsLabel = strings.splitTunnelTabApps,
                domainsLabel = strings.splitTunnelTabDomains,
                onSelected = { selectedTab = it },
            )
            when (selectedTab) {
                SplitTunnelContourTab.Apps -> SplitTunnelAppsContour(
                    strings = strings,
                    state = state,
                    countryPresetAvailable = countryPresetAvailable,
                    countryPresetFlag = countryPresetFlag,
                    onEnabledChange = onSplitTunnelAppsEnabledChange,
                    onModeChange = onSplitTunnelAppsModeChange,
                    onAppToggle = onSplitTunnelAppToggle,
                    onCountryPresetChange = onCountryPresetChange,
                )
                SplitTunnelContourTab.Domains -> SplitTunnelDomainsContour(
                    strings = strings,
                    state = state,
                    excludeAtoms = domainBypassAtoms,
                    includeAtoms = includeDomainAtoms,
                    saveError = domainBypassSaveError,
                    onEnabledChange = onSplitTunnelDomainsEnabledChange,
                    onModeChange = onSplitTunnelDomainsModeChange,
                    onDomainAdd = onSplitTunnelDomainAdd,
                    onDomainRemove = onSplitTunnelDomainRemove,
                    onDomainBulkSave = onSplitTunnelDomainSave,
                    onDomainBypassChange = onDomainBypassChange,
                    countryPresetAvailable = countryPresetAvailable,
                    countryPresetFlag = countryPresetFlag,
                )
            }
            SplitTunnelSystemRulesRow(
                label = strings.splitTunnelSystemRules,
                onClick = { showSystemRules = true },
            )
            Spacer(modifier = Modifier.height(if (state.splitTunnelApplyPending) 72.dp else 24.dp))
        }
        if (state.splitTunnelApplyPending) {
            SplitTunnelApplyBanner(
                text = strings.splitTunnelApplyBanner,
                actionLabel = strings.splitTunnelApplyAction,
                onApply = onSplitTunnelApply,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
    if (showSystemRules) {
        PlexusAlertDialog(
            onDismissRequest = { showSystemRules = false },
            confirmButton = {
                TextButton(onClick = { showSystemRules = false }) {
                    Text(text = "OK")
                }
            },
            title = { Text(text = strings.splitTunnelSystemRules) },
            text = { Text(text = strings.splitTunnelSystemRulesBody) },
        )
    }
}

private enum class SplitTunnelContourTab { Apps, Domains }

@Composable
private fun SplitTunnelSyncPill(
    enabled: Boolean,
    busy: Boolean,
    labelOn: String,
    labelOff: String,
    onClick: () -> Unit,
) {
    val colors = plexusSemanticColors()
    Surface(
        modifier = Modifier.clip(RoundedCornerShape(20.dp)),
        color = if (enabled) colors.accentBrand.copy(alpha = 0.12f) else colors.surface,
        shape = RoundedCornerShape(20.dp),
        border = ButtonDefaults.outlinedButtonBorder(enabled = true).copy(
            brush = androidx.compose.ui.graphics.SolidColor(
                if (enabled) colors.accentBrand else colors.surfaceRaised,
            ),
        ),
        onClick = onClick,
        enabled = !busy,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .background(
                        if (enabled) colors.accentBrand else colors.textMuted,
                        CircleShape,
                    ),
            )
            Text(
                text = if (enabled) labelOn else labelOff,
                color = if (enabled) colors.accentBrand else colors.textMuted,
                fontSize = PlexusTypography.Caption.fontSize,
                lineHeight = PlexusTypography.Caption.lineHeight,
            )
        }
    }
}

@Composable
private fun SplitTunnelContourTabs(
    selected: SplitTunnelContourTab,
    appsActive: Boolean,
    domainsActive: Boolean,
    appsLabel: String,
    domainsLabel: String,
    onSelected: (SplitTunnelContourTab) -> Unit,
) {
    val colors = plexusSemanticColors()
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(PlexusRadius.Card),
        color = colors.surface,
    ) {
        Row(modifier = Modifier.padding(4.dp)) {
            listOf(
                SplitTunnelContourTab.Apps to appsLabel,
                SplitTunnelContourTab.Domains to domainsLabel,
            ).forEach { (tab, label) ->
                val active = selected == tab
                val contourOn = if (tab == SplitTunnelContourTab.Apps) appsActive else domainsActive
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(PlexusRadius.Control)),
                    color = if (active) colors.surfaceRaised else colors.surface,
                    shape = RoundedCornerShape(PlexusRadius.Control),
                    onClick = { onSelected(tab) },
                ) {
                    Row(
                        modifier = Modifier.padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .background(
                                    if (contourOn) colors.accentBrand else colors.textMuted,
                                    CircleShape,
                                ),
                        )
                        Text(
                            text = label,
                            modifier = Modifier.padding(start = 8.dp),
                            color = if (active) colors.textPrimary else colors.textMuted,
                            fontSize = PlexusTypography.BodySmall.fontSize,
                            lineHeight = PlexusTypography.BodySmall.lineHeight,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SplitTunnelModeSelector(
    mode: SplitTunnelMode,
    excludeTitle: String,
    excludeDescription: String,
    includeTitle: String,
    includeDescription: String,
    onModeChange: (SplitTunnelMode) -> Unit,
) {
    val colors = plexusSemanticColors()
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(
            Triple(SplitTunnelMode.Exclude, excludeTitle, excludeDescription),
            Triple(SplitTunnelMode.Include, includeTitle, includeDescription),
        ).forEach { (option, title, description) ->
            val active = mode == option
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(PlexusRadius.Control)),
                color = if (active) colors.accentBrand.copy(alpha = 0.12f) else colors.background,
                shape = RoundedCornerShape(PlexusRadius.Control),
                border = ButtonDefaults.outlinedButtonBorder(enabled = true).copy(
                    brush = androidx.compose.ui.graphics.SolidColor(
                        if (active) colors.accentBrand else colors.surfaceRaised,
                    ),
                ),
                onClick = { onModeChange(option) },
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text(
                        text = title,
                        color = if (active) colors.accentBrand else colors.textPrimary,
                        fontSize = PlexusTypography.BodySmall.fontSize,
                        lineHeight = PlexusTypography.BodySmall.lineHeight,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = description,
                        color = colors.textMuted,
                        fontSize = PlexusTypography.Caption.fontSize,
                        lineHeight = PlexusTypography.Caption.lineHeight,
                    )
                }
            }
        }
    }
}

@Composable
private fun SplitTunnelAccentButton(
    text: String,
    enabled: Boolean,
    containerColor: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    verticalPadding: androidx.compose.ui.unit.Dp = 9.dp,
) {
    val colors = plexusSemanticColors()
    Surface(
        modifier = modifier.clip(RoundedCornerShape(PlexusRadius.Popover)),
        shape = RoundedCornerShape(PlexusRadius.Popover),
        color = if (enabled) containerColor else colors.elementHover,
        onClick = onClick,
        enabled = enabled,
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = verticalPadding),
            color = if (enabled) PlexusBrandColors.Space950 else colors.textMuted,
            fontSize = PlexusTypography.Button.fontSize,
            lineHeight = PlexusTypography.Button.lineHeight,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun SplitTunnelContourCard(
    title: String,
    subtitle: String,
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = plexusSemanticColors()
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(PlexusRadius.Card),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.border),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        color = colors.textPrimary,
                        fontSize = PlexusTypography.Body.fontSize,
                        lineHeight = PlexusTypography.Body.lineHeight,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = subtitle,
                        color = colors.textMuted,
                        fontSize = PlexusTypography.Caption.fontSize,
                        lineHeight = PlexusTypography.Caption.lineHeight,
                    )
                }
                Switch(
                    checked = enabled,
                    enabled = true,
                    onCheckedChange = onEnabledChange,
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = colors.accentBrand,
                        checkedBorderColor = colors.accentBrand,
                    ),
                )
            }
            Box {
                Column(
                    modifier = Modifier.alpha(if (enabled) 1f else 0.38f),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    content = content,
                )
                if (!enabled) {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {},
                            ),
                    )
                }
            }
        }
    }
}

@Composable
private fun SplitTunnelAppsContour(
    strings: SettingsScreenStrings,
    state: VpnSettingsUiState,
    countryPresetAvailable: Boolean,
    countryPresetFlag: String? = null,
    onEnabledChange: (Boolean) -> Unit,
    onModeChange: (SplitTunnelMode) -> Unit,
    onAppToggle: (SplitTunnelMode, String, Boolean) -> Unit,
    onCountryPresetChange: (Boolean) -> Unit,
) {
    SplitTunnelContourCard(
        title = strings.splitTunnelAppsContourTitle,
        subtitle = strings.splitTunnelAppsContourSubtitle,
        enabled = state.splitTunnelAppsEnabled,
        onEnabledChange = onEnabledChange,
    ) {
        SplitTunnelModeSelector(
            mode = state.splitTunnelAppsMode,
            excludeTitle = strings.splitTunnelModeExclude,
            excludeDescription = strings.splitTunnelModeAppsExcludeDescription,
            includeTitle = strings.splitTunnelModeInclude,
            includeDescription = strings.splitTunnelModeAppsIncludeDescription,
            onModeChange = onModeChange,
        )
        if (state.splitTunnelAppsMode == SplitTunnelMode.Exclude) {
            CountryPresetRow(
                flag = countryPresetFlag,
                title = strings.countryPresetAppsBoxTitle,
                subtitle = if (countryPresetAvailable) {
                    strings.countryPresetAppsBoxSub
                } else {
                    strings.countryPresetBoxUnsupportedSub
                },
                checked = state.countryPresetEnabled,
                onCheckedChange = onCountryPresetChange,
                enabled = countryPresetAvailable,
            )
        }
        val selectedPackages = if (state.splitTunnelAppsMode == SplitTunnelMode.Include) {
            state.splitTunnelInclusions
        } else {
            state.splitTunnelExclusions
        }
        SelectableAppPicker(
            searchLabel = strings.splitTunnelSearchLabel,
            noAppsText = strings.splitTunnelNoApps,
            onlySelectedLabel = strings.splitTunnelOnlySelected,
            counterText = java.lang.String.format(
                if (state.splitTunnelAppsMode == SplitTunnelMode.Include) {
                    strings.splitTunnelAppsThroughCount
                } else {
                    strings.splitTunnelAppsBypassCount
                },
                selectedPackages.size,
            ),
            apps = state.splitTunnelApps,
            selectedPackages = selectedPackages,
            onAppToggle = { packageName, selected ->
                onAppToggle(state.splitTunnelAppsMode, packageName, selected)
            },
        )
    }
}

@Composable
private fun SplitTunnelDomainsContour(
    strings: SettingsScreenStrings,
    state: VpnSettingsUiState,
    excludeAtoms: List<String>,
    includeAtoms: List<String>,
    saveError: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    onModeChange: (SplitTunnelMode) -> Unit,
    onDomainAdd: (String) -> Boolean,
    onDomainRemove: (String) -> Unit,
    onDomainBulkSave: (SplitTunnelMode, String) -> Boolean,
    onDomainBypassChange: (Boolean) -> Unit,
    countryPresetAvailable: Boolean,
    countryPresetFlag: String? = null,
) {
    SplitTunnelContourCard(
        title = strings.splitTunnelDomainsContourTitle,
        subtitle = strings.splitTunnelDomainsContourSubtitle,
        enabled = state.splitTunnelDomainsEnabled,
        onEnabledChange = onEnabledChange,
    ) {
        SplitTunnelModeSelector(
            mode = state.splitTunnelDomainsMode,
            excludeTitle = strings.splitTunnelModeExclude,
            excludeDescription = strings.splitTunnelModeDomainsExcludeDescription,
            includeTitle = strings.splitTunnelModeInclude,
            includeDescription = strings.splitTunnelModeDomainsIncludeDescription,
            onModeChange = onModeChange,
        )
        if (state.splitTunnelDomainsMode == SplitTunnelMode.Exclude) {
            CountryPresetRow(
                flag = countryPresetFlag,
                title = strings.countryPresetDomainsBoxTitle,
                subtitle = if (countryPresetAvailable) {
                    strings.countryPresetDomainsBoxSub
                } else {
                    strings.countryPresetBoxUnsupportedSub
                },
                checked = state.domainBypassEnabled,
                onCheckedChange = onDomainBypassChange,
                enabled = countryPresetAvailable,
            )
        }
        val atoms = if (state.splitTunnelDomainsMode == SplitTunnelMode.Include) includeAtoms else excludeAtoms
        SplitTunnelDomainEditor(
            strings = strings,
            atoms = atoms,
            saveError = saveError,
            mode = state.splitTunnelDomainsMode,
            onDomainAdd = onDomainAdd,
            onDomainRemove = onDomainRemove,
            onDomainBulkSave = onDomainBulkSave,
        )
    }
}

@Composable
private fun SplitTunnelDomainEditor(
    strings: SettingsScreenStrings,
    atoms: List<String>,
    saveError: Boolean,
    mode: SplitTunnelMode,
    onDomainAdd: (String) -> Boolean,
    onDomainRemove: (String) -> Unit,
    onDomainBulkSave: (SplitTunnelMode, String) -> Boolean,
) {
    val colors = plexusSemanticColors()
    var input by remember { mutableStateOf("") }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            modifier = Modifier.weight(1f),
            placeholder = { Text(strings.splitTunnelAddDomainHint) },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = colors.accentBrand,
                cursorColor = colors.accentBrand,
            ),
        )
        SplitTunnelAccentButton(
            text = strings.splitTunnelAddDomainButton,
            enabled = input.isNotBlank(),
            containerColor = colors.accentBrand,
            onClick = {
                if (onDomainAdd(input)) input = ""
            },
            verticalPadding = 18.dp,
        )
    }
    if (saveError) {
        SettingsCaption(text = strings.countryPresetSaveError, emphasis = true)
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = java.lang.String.format(
                if (mode == SplitTunnelMode.Include) {
                    strings.splitTunnelDomainsThroughCount
                } else {
                    strings.splitTunnelDomainsBypassCount
                },
                atoms.size,
            ),
            modifier = Modifier.weight(1f),
            color = colors.textMuted,
            fontSize = PlexusTypography.Caption.fontSize,
            lineHeight = PlexusTypography.Caption.lineHeight,
        )
        DomainBypassRulesRow(
            label = strings.splitTunnelBulkEdit,
            dialogTitle = strings.splitTunnelBulkEdit,
            syntaxNote = strings.countryPresetRulesSyntax,
            emptyText = strings.countryPresetRulesEmpty,
            atoms = atoms,
            editable = true,
            saving = false,
            saveError = saveError,
            signInHint = strings.countryPresetEditSignIn,
            saveErrorText = strings.countryPresetSaveError,
            saveText = strings.save,
            cancelText = strings.cancel,
            onSave = { raw -> onDomainBulkSave(mode, raw) },
            compact = true,
        )
    }
    if (atoms.isEmpty()) {
        SettingsCaption(text = strings.splitTunnelDomainsEmpty)
    } else {
        Column {
            atoms.forEachIndexed { index, atom ->
                if (index > 0) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 0.5.dp)
                            .background(colors.border.copy(alpha = 0.5f)),
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = atom,
                        modifier = Modifier.weight(1f),
                        color = colors.textPrimary,
                        fontSize = PlexusTypography.BodySmall.fontSize,
                        lineHeight = PlexusTypography.BodySmall.lineHeight,
                    )
                    IconButton(
                        onClick = { onDomainRemove(atom) },
                        modifier = Modifier.size(34.dp),
                    ) {
                        Text(
                            text = "×",
                            color = colors.textMuted,
                            fontSize = 16.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SplitTunnelSystemRulesRow(
    label: String,
    onClick: () -> Unit,
) {
    val colors = plexusSemanticColors()
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(PlexusRadius.Card)),
        color = colors.surface,
        shape = RoundedCornerShape(PlexusRadius.Card),
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                modifier = Modifier.weight(1f),
                color = colors.accentBrand,
                fontSize = PlexusTypography.BodySmall.fontSize,
                lineHeight = PlexusTypography.BodySmall.lineHeight,
                fontWeight = FontWeight.SemiBold,
            )
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = colors.accentBrand,
            )
        }
    }
}

@Composable
private fun SplitTunnelApplyBanner(
    text: String,
    actionLabel: String,
    onApply: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = plexusSemanticColors()
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .safeDrawingPadding()
            .padding(12.dp),
        shape = RoundedCornerShape(PlexusRadius.Card),
        color = colors.surfaceRaised,
        border = ButtonDefaults.outlinedButtonBorder(enabled = true).copy(
            brush = androidx.compose.ui.graphics.SolidColor(colors.warning),
        ),
        shadowElevation = 8.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = text,
                modifier = Modifier.weight(1f),
                color = colors.warning,
                fontSize = PlexusTypography.Caption.fontSize,
                lineHeight = PlexusTypography.Caption.lineHeight,
            )
            SplitTunnelAccentButton(
                text = actionLabel,
                enabled = true,
                containerColor = PlexusBrandColors.Amber500,
                onClick = onApply,
            )
        }
    }
}

@Composable
private fun DnsFilteringSettingsScreen(
    strings: SettingsScreenStrings,
    state: VpnSettingsUiState,
    onBack: () -> Unit,
    onDnsFilterEnabledChange: (Boolean) -> Unit,
    onDnsFilterAdsTrackersEnabledChange: (Boolean) -> Unit,
    onDnsFilterThreatsEnabledChange: (Boolean) -> Unit,
    allowlistSaving: Boolean,
    allowlistSaveError: Boolean,
    onAllowlistSave: (String) -> Boolean,
    modifier: Modifier = Modifier,
) {
    SettingsScaffold(
        title = strings.dnsFilterTitle,
        backContentDescription = strings.back,
        onBack = onBack,
        modifier = modifier,
    ) {
        SettingsSection(title = null) {
            FeatureSwitchRow(
                title = strings.enableDnsFiltering,
                checked = state.dnsFilterEnabled,
                enabled = true,
                onCheckedChange = onDnsFilterEnabledChange,
            )
            SettingsCaption(text = strings.dnsFilterDescription)
            if (state.tunnelActive) {
                SettingsCaption(text = strings.dnsFilterActiveTunnelNotice, emphasis = true)
            }
        }
        SettingsSection(title = strings.dnsFilterCategoriesTitle) {
            FeatureSwitchRow(
                title = strings.dnsFilterAdsTitle,
                checked = state.dnsFilterAdsTrackersEnabled,
                enabled = state.dnsFilterEnabled,
                onCheckedChange = onDnsFilterAdsTrackersEnabledChange,
            )
            SettingsCaption(text = strings.dnsFilterAdsDescription)
            FeatureSwitchRow(
                title = strings.dnsFilterThreatsTitle,
                checked = state.dnsFilterThreatsEnabled,
                enabled = state.dnsFilterEnabled,
                onCheckedChange = onDnsFilterThreatsEnabledChange,
            )
            SettingsCaption(text = strings.dnsFilterThreatsDescription)
        }
        SettingsSection(title = strings.dnsFilterAllowlistTitle) {
            DomainBypassRulesRow(
                label = strings.dnsFilterAllowlistTitle,
                dialogTitle = strings.dnsFilterAllowlistTitle,
                syntaxNote = strings.dnsFilterAllowlistSyntax,
                emptyText = strings.dnsFilterAllowlistEmpty,
                atoms = state.dnsFilterAllowlist,
                editable = true,
                saving = allowlistSaving,
                saveError = allowlistSaveError,
                signInHint = "",
                saveErrorText = strings.dnsFilterAllowlistSaveError,
                saveText = strings.save,
                cancelText = strings.cancel,
                onSave = onAllowlistSave,
            )
        }
        SettingsSection(title = strings.dnsFilterLimitsTitle) {
            SettingsCaption(text = strings.dnsFilterLimitsDescription)
        }
        SettingsSection(title = strings.dnsFilterSourcesTitle) {
            SettingsCaption(text = strings.dnsFilterSourcesDescription)
        }
    }
}

private enum class NightSaverTimeTarget {
    Start,
    End,
}

@Composable
private fun NightSaverSettingsScreen(
    strings: SettingsScreenStrings,
    state: VpnSettingsUiState,
    onBack: () -> Unit,
    onNightSaverEnabledChange: (Boolean) -> Unit,
    onNightSaverWindowChange: (Int, Int) -> Unit,
    onNightSaverTrafficLimitEnabledChange: (Boolean) -> Unit,
    onNightSaverAppToggle: (String, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var editingTime by remember { mutableStateOf<NightSaverTimeTarget?>(null) }
    SettingsScaffold(
        title = strings.nightSaverTitle,
        backContentDescription = strings.back,
        onBack = onBack,
        modifier = modifier,
    ) {
        SettingsSection(title = null) {
            FeatureSwitchRow(
                title = strings.enableNightSaver,
                checked = state.nightSaverEnabled,
                enabled = true,
                onCheckedChange = onNightSaverEnabledChange,
            )
            SettingsCaption(text = strings.nightSaverDescription)
        }
        SettingsSection(title = strings.nightSaverScheduleTitle) {
            NightSaverTimeRow(
                label = strings.nightSaverStartLabel,
                minuteOfDay = state.nightSaverStartMinute,
                onClick = { editingTime = NightSaverTimeTarget.Start },
            )
            NightSaverTimeRow(
                label = strings.nightSaverEndLabel,
                minuteOfDay = state.nightSaverEndMinute,
                onClick = { editingTime = NightSaverTimeTarget.End },
            )
            if (state.nightSaverStartMinute == state.nightSaverEndMinute) {
                SettingsCaption(text = strings.nightSaverCollapsedWarning, emphasis = true)
            }
        }
        SettingsSection(title = null) {
            FeatureSwitchRow(
                title = strings.nightSaverTrafficLimitTitle,
                checked = state.nightSaverTrafficLimitEnabled,
                enabled = state.nightSaverEnabled,
                onCheckedChange = onNightSaverTrafficLimitEnabledChange,
            )
            SettingsCaption(text = strings.nightSaverTrafficLimitDescription)
        }
        if (state.nightSaverEnabled && state.nightSaverTrafficLimitEnabled) {
            SettingsSection(title = strings.nightSaverAppsTitle) {
                SettingsCaption(text = strings.nightSaverAppsDescription)
                SelectableAppPicker(
                    searchLabel = strings.splitTunnelSearchLabel,
                    noAppsText = strings.splitTunnelNoApps,
                    onlySelectedLabel = strings.splitTunnelOnlySelected,
                    apps = state.splitTunnelApps,
                    selectedPackages = state.nightSaverAllowedApps,
                    onAppToggle = onNightSaverAppToggle,
                )
                SettingsCaption(text = strings.nightSaverSystemNote)
            }
        }
    }
    val editing = editingTime
    if (editing != null) {
        NightSaverTimeDialog(
            title = strings.nightSaverTimeDialogTitle,
            hourLabel = strings.nightSaverHourLabel,
            minuteLabel = strings.nightSaverMinuteLabel,
            save = strings.save,
            cancel = strings.cancel,
            initialMinute = if (editing == NightSaverTimeTarget.Start) state.nightSaverStartMinute else state.nightSaverEndMinute,
            onDismiss = { editingTime = null },
            onSave = { minute ->
                if (editing == NightSaverTimeTarget.Start) {
                    onNightSaverWindowChange(minute, state.nightSaverEndMinute)
                } else {
                    onNightSaverWindowChange(state.nightSaverStartMinute, minute)
                }
                editingTime = null
            },
        )
    }
}

@Composable
private fun NightSaverTimeRow(
    label: String,
    minuteOfDay: Int,
    onClick: () -> Unit,
) {
    val colors = plexusSemanticColors()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(PlexusRadius.Control))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            color = colors.textPrimary,
            fontSize = PlexusTypography.BodySmall.fontSize,
            lineHeight = PlexusTypography.BodySmall.lineHeight,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = formatNightSaverMinute(minuteOfDay),
            color = colors.accentBrand,
            fontSize = PlexusTypography.BodySmall.fontSize,
            lineHeight = PlexusTypography.BodySmall.lineHeight,
            fontWeight = FontWeight.Bold,
        )
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = colors.accentBrand,
        )
    }
}

@Composable
private fun NightSaverTimeDialog(
    title: String,
    hourLabel: String,
    minuteLabel: String,
    save: String,
    cancel: String,
    initialMinute: Int,
    onDismiss: () -> Unit,
    onSave: (Int) -> Unit,
) {
    var hourText by remember(initialMinute) { mutableStateOf((initialMinute / 60).toString()) }
    var minuteText by remember(initialMinute) { mutableStateOf(twoDigitNightSaverPart(initialMinute % 60)) }
    val hour = hourText.toIntOrNull()
    val minute = minuteText.toIntOrNull()
    val validMinute = if (hour != null && minute != null && hour in 0..23 && minute in 0..59) {
        hour * 60 + minute
    } else {
        null
    }
    PlexusAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = hourText,
                    onValueChange = { value -> hourText = value.filter(Char::isDigit).take(2) },
                    modifier = Modifier.weight(1f),
                    label = { Text(hourLabel) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                OutlinedTextField(
                    value = minuteText,
                    onValueChange = { value -> minuteText = value.filter(Char::isDigit).take(2) },
                    modifier = Modifier.weight(1f),
                    label = { Text(minuteLabel) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = validMinute != null,
                onClick = { validMinute?.let(onSave) },
            ) {
                Text(save)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(cancel)
            }
        },
    )
}

private fun formatNightSaverMinute(minuteOfDay: Int): String {
    val normalized = minuteOfDay.coerceIn(0, 24 * 60 - 1)
    return twoDigitNightSaverPart(normalized / 60) + ":" + twoDigitNightSaverPart(normalized % 60)
}

private fun twoDigitNightSaverPart(value: Int): String = if (value < 10) "0$value" else value.toString()

@Composable
private fun KillSwitchSettingsScreen(
    strings: SettingsScreenStrings,
    state: VpnSettingsUiState,
    capabilities: PlatformCapabilities,
    onBack: () -> Unit,
    onKillSwitchEnabledChange: (Boolean) -> Unit,
    onOpenSystemVpnSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = plexusSemanticColors()
    SettingsScaffold(
        title = strings.killSwitchTitle,
        backContentDescription = strings.back,
        onBack = onBack,
        modifier = modifier,
    ) {
        SettingsSection(title = null) {
            FeatureSwitchRow(
                title = strings.enableKillSwitch,
                checked = state.killSwitchEnabled,
                enabled = capabilities.softKillSwitch,
                onCheckedChange = onKillSwitchEnabledChange,
            )
            SettingsCaption(
                text = if (capabilities.softKillSwitch) {
                    strings.killSwitchDescription
                } else {
                    strings.killSwitchUnsupported
                },
            )
        }
        if (!capabilities.hardKillSwitch) {
            SettingsSection(title = strings.hardKillSwitchTitle) {
                SettingsCaption(text = strings.hardKillSwitchDescription)
                if (state.splitTunnelEnabled) {
                    SettingsCaption(text = strings.hardKillSwitchSplitNote)
                }
                if (state.hardLockdownEnabled != true) {
                    SettingsCaption(text = strings.hardKillSwitchWarning, emphasis = true)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = if (state.hardLockdownEnabled == false) Icons.Default.Warning else Icons.Default.Lock,
                        contentDescription = null,
                        tint = when (state.hardLockdownEnabled) {
                            true -> colors.success
                            false -> colors.warning
                            null -> colors.textMuted
                        },
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = when (state.hardLockdownEnabled) {
                            true -> strings.hardKillSwitchEnabled
                            false -> strings.hardKillSwitchDisabled
                            null -> strings.hardKillSwitchUnknown
                        },
                        color = when (state.hardLockdownEnabled) {
                            true -> colors.success
                            false -> colors.warning
                            null -> colors.textMuted
                        },
                        fontSize = PlexusTypography.Caption.fontSize,
                        lineHeight = PlexusTypography.Caption.lineHeight,
                        fontWeight = if (state.hardLockdownEnabled != null) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onOpenSystemVpnSettings) {
                        Text(strings.openSystemVpnSettings)
                    }
                }
            }
        }
    }
}

@Composable
private fun ReliabilitySettingsScreen(
    strings: SettingsScreenStrings,
    state: VpnSettingsUiState,
    onBack: () -> Unit,
    onBatteryOptimizationAction: () -> Unit,
    onOpenSystemVpnSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = plexusSemanticColors()
    SettingsScaffold(
        title = strings.reliabilityTitle,
        backContentDescription = strings.back,
        onBack = onBack,
        modifier = modifier,
    ) {
        SettingsSection(title = strings.batteryOptimizationSectionTitle) {
            SettingsCaption(text = strings.batteryOptimizationDescription)
            Text(
                text = when (state.batteryOptimizationExempt) {
                    true -> strings.batteryOptimizationStateExempted
                    false -> strings.batteryOptimizationStateRestricted
                    null -> strings.reliabilityBatteryUnknown
                },
                modifier = Modifier.fillMaxWidth(),
                color = when (state.batteryOptimizationExempt) {
                    false -> colors.warning
                    else -> colors.textMuted
                },
                fontSize = PlexusTypography.Caption.fontSize,
                lineHeight = PlexusTypography.Caption.lineHeight,
            )
            if (state.batteryOptimizationExempt != true) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onBatteryOptimizationAction) {
                        Text(strings.batteryOptimizationAction)
                    }
                }
            }
        }
        SettingsSection(title = strings.reliabilityAlwaysOnTitle) {
            SettingsCaption(text = strings.reliabilityAlwaysOnDescription)
            // Always-on and lockdown are sampled together on the live service,
            // so the combined row can speak about leak protection rather than
            // mere enrollment. Restart-only still leaves a direct-traffic gap —
            // it is honest to show it with the same caution color as off.
            val alwaysOnProtected = state.alwaysOnEnabled == true && state.hardLockdownEnabled == true
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = if (state.alwaysOnEnabled == false) Icons.Default.Warning else Icons.Default.Lock,
                    contentDescription = null,
                    tint = when {
                        alwaysOnProtected -> colors.success
                        state.alwaysOnEnabled == null -> colors.textMuted
                        else -> colors.warning
                    },
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = when {
                        alwaysOnProtected -> strings.reliabilityAlwaysOnStateProtected
                        state.alwaysOnEnabled == true -> strings.reliabilityAlwaysOnStateRestart
                        state.alwaysOnEnabled == false -> strings.reliabilityAlwaysOnStateOff
                        else -> strings.reliabilityAlwaysOnStateUnknown
                    },
                    color = when {
                        alwaysOnProtected -> colors.success
                        state.alwaysOnEnabled == null -> colors.textMuted
                        else -> colors.warning
                    },
                    fontSize = PlexusTypography.Caption.fontSize,
                    lineHeight = PlexusTypography.Caption.lineHeight,
                    fontWeight = if (state.alwaysOnEnabled != null) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
            if (state.alwaysOnEnabled != true) {
                SettingsCaption(text = strings.reliabilityAlwaysOnSteps)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onOpenSystemVpnSettings) {
                    Text(strings.openSystemVpnSettings)
                }
            }
        }
    }
}

@Composable
private fun DiagnosticsSettingsScreen(
    strings: SettingsScreenStrings,
    state: VpnSettingsUiState,
    onBack: () -> Unit,
    onDiagnosticsVerboseEnabledChange: (Boolean) -> Unit,
    onAvailabilityReportingEnabledChange: (Boolean) -> Unit,
    onShowConnectionRouteChange: (Boolean) -> Unit,
    onExportDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsScaffold(
        title = strings.diagnosticsTitle,
        backContentDescription = strings.back,
        onBack = onBack,
        modifier = modifier,
    ) {
        SettingsSection(title = null) {
            FeatureSwitchRow(
                title = strings.diagnosticsVerboseTitle,
                checked = state.diagnosticsVerboseEnabled,
                enabled = true,
                onCheckedChange = onDiagnosticsVerboseEnabledChange,
            )
            SettingsCaption(text = strings.diagnosticsVerboseDescription)
        }
        SettingsSection(title = null) {
            FeatureSwitchRow(
                title = strings.availabilityReportingTitle,
                checked = state.availabilityReportingEnabled,
                enabled = true,
                onCheckedChange = onAvailabilityReportingEnabledChange,
            )
            SettingsCaption(text = strings.availabilityReportingDescription)
        }
        if (state.experimentalRevealed) {
            SettingsSection(title = null) {
                FeatureSwitchRow(
                    title = strings.connectionRouteTitle,
                    checked = state.showConnectionRoute,
                    enabled = true,
                    onCheckedChange = onShowConnectionRouteChange,
                )
                SettingsCaption(text = strings.connectionRouteDescription)
            }
        }
        SettingsSection(title = strings.diagnosticsExportTitle) {
            SettingsCaption(text = strings.diagnosticsPrivacyDescription)
            SettingsCaption(text = strings.diagnosticsExportDescription)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                Button(onClick = onExportDiagnostics) {
                    Text(strings.diagnosticsExportAction)
                }
            }
        }
    }
}

@Composable
internal fun SettingsScaffold(
    title: String,
    backContentDescription: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    scrollState: ScrollState = rememberScrollState(),
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val colors = plexusSemanticColors()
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
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = backContentDescription,
                        tint = colors.textPrimary,
                    )
                }
                Text(
                    text = title,
                    modifier = Modifier.weight(1f),
                    color = colors.textPrimary,
                    fontSize = PlexusTypography.Title.fontSize,
                    lineHeight = PlexusTypography.Title.lineHeight,
                    fontWeight = FontWeight.SemiBold,
                )
                trailing?.invoke()
            }
            content()
            Box(modifier = Modifier.padding(bottom = 12.dp))
        }
    }
}

@Composable
internal fun SettingsSection(
    title: String?,
    content: @Composable () -> Unit,
) {
    val colors = plexusSemanticColors()
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(PlexusRadius.Card),
        color = colors.surface,
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (title != null) {
                Text(
                    text = title,
                    color = colors.textMuted,
                    fontSize = PlexusTypography.Label.fontSize,
                    lineHeight = PlexusTypography.Label.lineHeight,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            content()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> ChoiceRow(
    title: String,
    choices: List<Pair<T, String>>,
    selected: T,
    onSelected: (T) -> Unit,
) {
    val colors = plexusSemanticColors()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            color = colors.textPrimary,
            fontSize = PlexusTypography.BodySmall.fontSize,
            lineHeight = PlexusTypography.BodySmall.lineHeight,
            fontWeight = FontWeight.SemiBold,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            choices.forEach { (value, label) ->
                val isSelected = value == selected
                Surface(
                    shape = RoundedCornerShape(PlexusRadius.Pill),
                    color = if (isSelected) colors.accentBrand.copy(alpha = 0.12f) else colors.surface,
                    border = androidx.compose.foundation.BorderStroke(
                        1.dp,
                        if (isSelected) colors.accentBrand else colors.borderStrong,
                    ),
                ) {
                    Text(
                        text = label,
                        modifier = Modifier
                            .clickable { onSelected(value) }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        color = if (isSelected) colors.textPrimary else colors.textMuted,
                        fontSize = PlexusTypography.Caption.fontSize,
                        lineHeight = PlexusTypography.Caption.lineHeight,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsNavigationRow(
    title: String,
    summary: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = plexusSemanticColors()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(PlexusRadius.Control))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                color = if (enabled) colors.textPrimary else colors.textMuted,
                fontSize = PlexusTypography.BodySmall.fontSize,
                lineHeight = PlexusTypography.BodySmall.lineHeight,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = summary,
                color = colors.textMuted,
                fontSize = PlexusTypography.Caption.fontSize,
                lineHeight = PlexusTypography.Caption.lineHeight,
                maxLines = 2,
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = if (enabled) colors.accentBrand else colors.textMuted,
        )
    }
}

@Composable
private fun FeatureSwitchRow(
    title: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = plexusSemanticColors()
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
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedTrackColor = colors.accentBrand,
                checkedBorderColor = colors.accentBrand,
            ),
        )
    }
}

@Composable
private fun DomainBypassRulesRow(
    label: String,
    dialogTitle: String,
    syntaxNote: String,
    emptyText: String,
    atoms: List<String>,
    editable: Boolean,
    saving: Boolean,
    saveError: Boolean,
    signInHint: String,
    saveErrorText: String,
    saveText: String,
    cancelText: String,
    onSave: (String) -> Boolean,
    editTrigger: Int = 0,
    compact: Boolean = false,
) {
    val colors = plexusSemanticColors()
    var open by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    LaunchedEffect(editTrigger) {
        if (editTrigger > 0) {
            draft = atoms.joinToString("\n")
            open = true
        }
    }
    if (compact) {
        Surface(
            modifier = Modifier.clip(RoundedCornerShape(PlexusRadius.Pill)),
            shape = RoundedCornerShape(PlexusRadius.Pill),
            color = colors.background,
            border = BorderStroke(1.dp, colors.border),
            onClick = {
                draft = atoms.joinToString("\n")
                open = true
            },
        ) {
            Text(
                text = label,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                color = colors.accentBrand,
                fontSize = PlexusTypography.Caption.fontSize,
                lineHeight = PlexusTypography.Caption.lineHeight,
                fontWeight = FontWeight.Medium,
            )
        }
    } else {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    draft = atoms.joinToString("\n")
                    open = true
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                modifier = Modifier.weight(1f),
                color = colors.accentBrand,
                fontSize = PlexusTypography.BodySmall.fontSize,
                lineHeight = PlexusTypography.BodySmall.lineHeight,
                fontWeight = FontWeight.SemiBold,
            )
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = colors.accentBrand,
            )
        }
    }
    if (open) {
        PlexusAlertDialog(
            onDismissRequest = { open = false },
            confirmButton = {
                if (editable) {
                    TextButton(
                        enabled = !saving,
                        onClick = {
                            if (onSave(draft)) open = false
                        },
                    ) {
                        Text(text = saveText)
                    }
                } else {
                    TextButton(onClick = { open = false }) {
                        Text(text = "OK")
                    }
                }
            },
            dismissButton = if (editable) {
                {
                    TextButton(onClick = { open = false }) {
                        Text(text = cancelText)
                    }
                }
            } else {
                null
            },
            title = { Text(text = dialogTitle) },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = syntaxNote,
                        modifier = Modifier.padding(bottom = 8.dp),
                        color = colors.textMuted,
                        fontSize = PlexusTypography.Caption.fontSize,
                        lineHeight = PlexusTypography.Caption.lineHeight,
                    )
                    if (editable) {
                        OutlinedTextField(
                            value = draft,
                            onValueChange = { draft = it },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 6,
                        )
                        if (draft.isBlank()) {
                            Text(
                                text = emptyText,
                                modifier = Modifier.padding(top = 8.dp),
                                color = colors.textMuted,
                                fontSize = PlexusTypography.Caption.fontSize,
                                lineHeight = PlexusTypography.Caption.lineHeight,
                            )
                        }
                    } else {
                        Text(
                            text = if (atoms.isEmpty()) emptyText else atoms.joinToString("\n"),
                            fontSize = PlexusTypography.BodySmall.fontSize,
                            lineHeight = PlexusTypography.BodySmall.lineHeight,
                        )
                        Text(
                            text = signInHint,
                            color = colors.textMuted,
                            fontSize = PlexusTypography.Caption.fontSize,
                            lineHeight = PlexusTypography.Caption.lineHeight,
                        )
                    }
                    if (saveError) {
                        Text(
                            text = saveErrorText,
                            color = colors.warning,
                            fontSize = PlexusTypography.Caption.fontSize,
                            lineHeight = PlexusTypography.Caption.lineHeight,
                        )
                    }
                }
            },
        )
    }
}

@Composable
private fun CountryPresetRow(
    flag: String?,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    val colors = plexusSemanticColors()
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(PlexusRadius.Control)),
        shape = RoundedCornerShape(PlexusRadius.Control),
        color = colors.background,
        border = BorderStroke(
            1.dp,
            if (checked && enabled) colors.accentBrand.copy(alpha = 0.6f) else colors.border,
        ),
        onClick = { if (enabled) onCheckedChange(!checked) },
    ) {
        Row(
            modifier = Modifier
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .then(if (enabled) Modifier else Modifier.alpha(0.45f)),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!flag.isNullOrEmpty()) {
                Text(
                    text = flag,
                    fontSize = 18.sp,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = colors.textPrimary,
                    fontSize = PlexusTypography.BodySmall.fontSize,
                    lineHeight = PlexusTypography.BodySmall.lineHeight,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = subtitle,
                    color = colors.textMuted,
                    fontSize = PlexusTypography.Caption.fontSize,
                    lineHeight = PlexusTypography.Caption.lineHeight,
                )
            }
            Checkbox(
                checked = checked && enabled,
                onCheckedChange = if (enabled) onCheckedChange else null,
                enabled = enabled,
                colors = CheckboxDefaults.colors(checkedColor = colors.accentBrand),
            )
        }
    }
}

@Composable
internal fun SettingsCaption(text: String, emphasis: Boolean = false) {
    val colors = plexusSemanticColors()
    Text(
        text = text,
        color = if (emphasis) colors.warning else colors.textMuted,
        fontSize = PlexusTypography.Caption.fontSize,
        lineHeight = PlexusTypography.Caption.lineHeight,
        textAlign = TextAlign.Justify,
    )
}

@Composable
private fun SelectableAppPicker(
    searchLabel: String,
    noAppsText: String,
    onlySelectedLabel: String,
    counterText: String = "",
    apps: List<SplitTunnelAppChoice>,
    selectedPackages: Set<String>,
    onAppToggle: (String, Boolean) -> Unit,
) {
    val colors = plexusSemanticColors()
    var query by remember { mutableStateOf("") }
    val selectedApps = apps.filter { it.packageName in selectedPackages }
    if (selectedApps.isNotEmpty()) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            selectedApps.forEach { app ->
                Surface(
                    modifier = Modifier.clip(RoundedCornerShape(PlexusRadius.Pill)),
                    shape = RoundedCornerShape(PlexusRadius.Pill),
                    color = colors.accentBrand.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, colors.accentBrand.copy(alpha = 0.6f)),
                    onClick = { onAppToggle(app.packageName, false) },
                ) {
                    Row(
                        modifier = Modifier.padding(start = 10.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = app.label,
                            color = colors.accentBrand,
                            fontSize = PlexusTypography.Caption.fontSize,
                            lineHeight = PlexusTypography.Caption.lineHeight,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                        Text(
                            text = "×",
                            color = colors.accentBrand,
                            fontSize = 13.sp,
                        )
                    }
                }
            }
        }
    }
    OutlinedTextField(
        value = query,
        onValueChange = { query = it },
        modifier = Modifier.fillMaxWidth(),
        placeholder = { Text(searchLabel) },
        leadingIcon = {
            Icon(
                imageVector = Icons.Filled.Search,
                contentDescription = null,
                tint = colors.textMuted,
            )
        },
        singleLine = true,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = colors.accentBrand,
            cursorColor = colors.accentBrand,
        ),
    )
    var onlySelected by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = counterText,
            modifier = Modifier.weight(1f),
            color = colors.textMuted,
            fontSize = PlexusTypography.Caption.fontSize,
            lineHeight = PlexusTypography.Caption.lineHeight,
        )
        Surface(
            modifier = Modifier.clip(RoundedCornerShape(PlexusRadius.Pill)),
            shape = RoundedCornerShape(PlexusRadius.Pill),
            color = if (onlySelected) colors.accentBrand.copy(alpha = 0.14f) else colors.background,
            border = BorderStroke(
                1.dp,
                if (onlySelected) colors.accentBrand else colors.border,
            ),
            onClick = { onlySelected = !onlySelected },
        ) {
            Text(
                text = onlySelectedLabel,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                color = if (onlySelected) colors.accentBrand else colors.textMuted,
                fontSize = PlexusTypography.Caption.fontSize,
                lineHeight = PlexusTypography.Caption.lineHeight,
                fontWeight = FontWeight.Medium,
            )
        }
    }
    val matchingApps = apps.filter {
        (query.isBlank() || it.label.contains(query, ignoreCase = true) || it.packageName.contains(query, ignoreCase = true))
            && (!onlySelected || it.packageName in selectedPackages)
    }
    val visibleApps = orderSplitTunnelApps(matchingApps, selectedPackages)
    if (visibleApps.isEmpty()) {
        SettingsCaption(text = noAppsText)
    } else {
        Column {
            visibleApps.forEachIndexed { index, app ->
                val excluded = app.packageName in selectedPackages
                if (index > 0) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 0.5.dp)
                            .background(colors.border.copy(alpha = 0.5f)),
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(PlexusRadius.Control))
                        .clickable { onAppToggle(app.packageName, !excluded) }
                        .padding(horizontal = 4.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (app.icon != null) {
                        Image(
                            bitmap = app.icon,
                            contentDescription = null,
                            modifier = Modifier.size(32.dp),
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .background(colors.surfaceRaised, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = app.label.firstOrNull()?.uppercase() ?: "?",
                                color = colors.textMuted,
                                fontSize = PlexusTypography.Caption.fontSize,
                                lineHeight = PlexusTypography.Caption.lineHeight,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = app.label,
                            color = colors.textPrimary,
                            fontSize = PlexusTypography.BodySmall.fontSize,
                            lineHeight = PlexusTypography.BodySmall.lineHeight,
                            maxLines = 1,
                        )
                        Text(
                            text = app.packageName,
                            color = colors.textMuted,
                            fontSize = PlexusTypography.Caption.fontSize,
                            lineHeight = PlexusTypography.Caption.lineHeight,
                            maxLines = 1,
                        )
                    }
                    Checkbox(
                        checked = excluded,
                        onCheckedChange = { checked -> onAppToggle(app.packageName, checked) },
                        colors = CheckboxDefaults.colors(checkedColor = colors.accentBrand),
                    )
                }
            }
        }
    }
}
