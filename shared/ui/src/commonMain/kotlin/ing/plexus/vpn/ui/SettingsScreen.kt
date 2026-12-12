package ing.plexus.vpn.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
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
    onSplitTunnelEnabledChange: (Boolean) -> Unit,
    onSplitTunnelModeChange: (SplitTunnelMode) -> Unit,
    onSplitTunnelAppToggle: (SplitTunnelMode, String, Boolean) -> Unit,
    onSplitTunnelSyncEnabledChange: (Boolean) -> Unit,
    onCountryPresetChange: (Boolean) -> Unit,
    onDomainBypassChange: (Boolean) -> Unit,
    onDnsFilterEnabledChange: (Boolean) -> Unit,
    onDnsFilterAdsTrackersEnabledChange: (Boolean) -> Unit,
    onDnsFilterThreatsEnabledChange: (Boolean) -> Unit,
    dnsFilterAllowlistSaving: Boolean,
    dnsFilterAllowlistSaveError: Boolean,
    dnsFilterAllowlistSaveSuccess: Boolean,
    onDnsFilterAllowlistSave: (String) -> Unit,
    countryPresetAvailable: Boolean,
    domainBypassAtoms: List<String>,
    includeDomainAtoms: List<String>,
    domainBypassEditable: Boolean,
    domainBypassSaving: Boolean,
    domainBypassSaveError: Boolean,
    domainBypassSaveSuccess: Boolean,
    domainPresetChecked: Boolean,
    domainPresetOverwriteNeeded: Boolean,
    onSplitTunnelDomainSave: (SplitTunnelMode, String) -> Unit,
    onDomainPresetOverwrite: () -> Unit,
    onKillSwitchEnabledChange: (Boolean) -> Unit,
    onOpenSystemVpnSettings: () -> Unit,
    onBatteryOptimizationAction: () -> Unit,
    onNightSaverEnabledChange: (Boolean) -> Unit,
    onNightSaverWindowChange: (Int, Int) -> Unit,
    onNightSaverTrafficLimitEnabledChange: (Boolean) -> Unit,
    onNightSaverAppToggle: (String, Boolean) -> Unit,
    onDiagnosticsVerboseEnabledChange: (Boolean) -> Unit,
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
            modifier = modifier,
        )
        SettingsPage.SplitTunneling -> SplitTunnelingSettingsScreen(
            strings = strings,
            state = state,
            capabilities = capabilities,
            onBack = { onPageChange(SettingsPage.Home) },
            onSplitTunnelEnabledChange = onSplitTunnelEnabledChange,
            onSplitTunnelModeChange = onSplitTunnelModeChange,
            onSplitTunnelAppToggle = onSplitTunnelAppToggle,
            onSplitTunnelSyncEnabledChange = onSplitTunnelSyncEnabledChange,
            onCountryPresetChange = onCountryPresetChange,
            onDomainBypassChange = onDomainBypassChange,
            countryPresetAvailable = countryPresetAvailable,
            domainBypassAtoms = domainBypassAtoms,
            includeDomainAtoms = includeDomainAtoms,
            domainBypassEditable = domainBypassEditable,
            domainBypassSaving = domainBypassSaving,
            domainBypassSaveError = domainBypassSaveError,
            domainBypassSaveSuccess = domainBypassSaveSuccess,
            domainPresetChecked = domainPresetChecked,
            domainPresetOverwriteNeeded = domainPresetOverwriteNeeded,
            onSplitTunnelDomainSave = onSplitTunnelDomainSave,
            onDomainPresetOverwrite = onDomainPresetOverwrite,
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
            allowlistSaveSuccess = dnsFilterAllowlistSaveSuccess,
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
    modifier: Modifier = Modifier,
) {
    SettingsScaffold(
        title = strings.title,
        backContentDescription = strings.back,
        onBack = onBack,
        modifier = modifier,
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
                icon = { Icon(Icons.Default.Share, contentDescription = null, tint = plexusSemanticColors().accentBrand, modifier = Modifier.size(20.dp)) },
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
                text = title.uppercase(),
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
                        text = pill.uppercase(),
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
    onSplitTunnelEnabledChange: (Boolean) -> Unit,
    onSplitTunnelModeChange: (SplitTunnelMode) -> Unit,
    onSplitTunnelAppToggle: (SplitTunnelMode, String, Boolean) -> Unit,
    onSplitTunnelSyncEnabledChange: (Boolean) -> Unit,
    onCountryPresetChange: (Boolean) -> Unit,
    onDomainBypassChange: (Boolean) -> Unit,
    countryPresetAvailable: Boolean,
    domainBypassAtoms: List<String>,
    includeDomainAtoms: List<String>,
    domainBypassEditable: Boolean,
    domainBypassSaving: Boolean,
    domainBypassSaveError: Boolean,
    domainBypassSaveSuccess: Boolean,
    domainPresetChecked: Boolean,
    domainPresetOverwriteNeeded: Boolean,
    onSplitTunnelDomainSave: (SplitTunnelMode, String) -> Unit,
    onDomainPresetOverwrite: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showPresetOverwriteWarning by remember { mutableStateOf(false) }
    var appListMode by remember(state.splitTunnelMode) { mutableStateOf(state.splitTunnelMode) }
    var showIncludePrepDialog by remember { mutableStateOf(false) }
    var includeDomainEditTrigger by remember { mutableStateOf(0) }
    val inclusionListEmpty = state.splitTunnelIncludeDomainAtoms.isNullOrEmpty() &&
        state.splitTunnelInclusions.isEmpty()
    SettingsScaffold(
        title = strings.splitTunnelTitle,
        backContentDescription = strings.back,
        onBack = onBack,
        modifier = modifier,
    ) {
        SettingsSection(title = null) {
            FeatureSwitchRow(
                title = strings.enableSplitTunneling,
                checked = state.splitTunnelEnabled,
                enabled = capabilities.perAppSplitTunneling,
                onCheckedChange = onSplitTunnelEnabledChange,
            )
            SettingsCaption(
                text = if (capabilities.perAppSplitTunneling) {
                    strings.splitTunnelDescription
                } else {
                    strings.splitTunnelUnsupported
                },
            )
            if (capabilities.perAppSplitTunneling && state.splitTunnelEnabled && state.tunnelActive) {
                SettingsCaption(text = strings.splitTunnelActiveTunnelNotice, emphasis = true)
            }
        }
        if (capabilities.perAppSplitTunneling) {
            SettingsSection(title = null) {
                SegmentedChoiceRow(
                    label = strings.splitTunnelModeTitle,
                    choices = listOf(
                        SplitTunnelMode.Exclude to strings.splitTunnelModeExclude,
                        SplitTunnelMode.Include to strings.splitTunnelModeInclude,
                    ),
                    selected = state.splitTunnelMode,
                    onSelected = { mode ->
                        if (mode == SplitTunnelMode.Include && inclusionListEmpty &&
                            state.splitTunnelMode != SplitTunnelMode.Include
                        ) {
                            showIncludePrepDialog = true
                        } else {
                            onSplitTunnelModeChange(mode)
                        }
                    },
                )
                SettingsCaption(
                    text = if (state.splitTunnelMode == SplitTunnelMode.Include) {
                        strings.splitTunnelModeIncludeDescription
                    } else {
                        strings.splitTunnelModeExcludeDescription
                    },
                )
            }
            SettingsSection(title = null) {
                FeatureSwitchRow(
                    title = strings.splitTunnelSyncTitle,
                    checked = state.splitTunnelSyncEnabled,
                    enabled = !state.splitTunnelSyncBusy,
                    onCheckedChange = onSplitTunnelSyncEnabledChange,
                )
                SettingsCaption(
                    text = if (state.splitTunnelSyncError) {
                        strings.splitTunnelSyncError
                    } else {
                        strings.splitTunnelSyncDescription
                    },
                    emphasis = state.splitTunnelSyncError,
                )
            }
        }
        if (capabilities.perAppSplitTunneling && state.splitTunnelMode == SplitTunnelMode.Exclude) {
            SettingsSection(title = strings.countryPresetTitle) {
                if (countryPresetAvailable) {
                    CountryPresetRow(
                        label = strings.countryPresetDescription,
                        checked = state.countryPresetEnabled,
                        onCheckedChange = onCountryPresetChange,
                    )
                    CountryPresetRow(
                        label = strings.countryPresetDomainsDescription,
                        checked = domainPresetChecked,
                        onCheckedChange = { enabled ->
                            if (enabled && domainPresetOverwriteNeeded) {
                                showPresetOverwriteWarning = true
                            } else {
                                onDomainBypassChange(enabled)
                            }
                        },
                    )
                    SettingsCaption(text = strings.countryPresetPrivacyNote)
                }
                SettingsCaption(text = strings.countryPresetCurrent)
                DomainBypassRulesRow(
                    label = strings.countryPresetViewRules,
                    dialogTitle = strings.countryPresetRulesTitle,
                    syntaxNote = strings.countryPresetRulesSyntax,
                    emptyText = strings.countryPresetRulesEmpty,
                    atoms = domainBypassAtoms,
                    editable = domainBypassEditable,
                    saving = domainBypassSaving,
                    saveError = domainBypassSaveError,
                    saveSuccess = domainBypassSaveSuccess,
                    signInHint = strings.countryPresetEditSignIn,
                    saveSuccessText = strings.countryPresetSaveSuccess,
                    saveErrorText = strings.countryPresetSaveError,
                    saveText = strings.save,
                    cancelText = strings.cancel,
                    onSave = { raw -> onSplitTunnelDomainSave(SplitTunnelMode.Exclude, raw) },
                )
                if (showPresetOverwriteWarning) {
                    PlexusAlertDialog(
                        onDismissRequest = { showPresetOverwriteWarning = false },
                        confirmButton = {
                            TextButton(onClick = {
                                showPresetOverwriteWarning = false
                                onDomainPresetOverwrite()
                            }) {
                                Text(text = strings.countryPresetOverwriteConfirm)
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showPresetOverwriteWarning = false }) {
                                Text(text = strings.cancel)
                            }
                        },
                        title = { Text(text = strings.countryPresetOverwriteTitle) },
                        text = { Text(text = strings.countryPresetOverwriteText) },
                    )
                }
            }
        }
        if (capabilities.perAppSplitTunneling) {
            SettingsSection(title = strings.splitTunnelIncludeRulesTitle) {
                DomainBypassRulesRow(
                    label = strings.splitTunnelIncludeRulesTitle,
                    dialogTitle = strings.splitTunnelIncludeRulesTitle,
                    syntaxNote = strings.countryPresetRulesSyntax,
                    emptyText = strings.splitTunnelIncludeRulesEmpty,
                    atoms = includeDomainAtoms,
                    editable = true,
                    saving = domainBypassSaving,
                    saveError = domainBypassSaveError,
                    saveSuccess = domainBypassSaveSuccess,
                    signInHint = strings.countryPresetEditSignIn,
                    saveSuccessText = strings.countryPresetSaveSuccess,
                    saveErrorText = strings.countryPresetSaveError,
                    saveText = strings.save,
                    cancelText = strings.cancel,
                    onSave = { raw -> onSplitTunnelDomainSave(SplitTunnelMode.Include, raw) },
                    editTrigger = includeDomainEditTrigger,
                )
                if (state.splitTunnelIncludeDomainAtoms.isNullOrEmpty() && state.splitTunnelInclusions.isEmpty()) {
                    SettingsCaption(text = strings.splitTunnelIncludeRulesEmpty, emphasis = true)
                }
            }
        }
        if (capabilities.perAppSplitTunneling) {
            val selectedPackages = if (appListMode == SplitTunnelMode.Include) {
                state.splitTunnelInclusions
            } else {
                state.splitTunnelExclusions
            }
            SettingsSection(title = strings.splitTunnelAppsTitle) {
                SegmentedChoiceRow(
                    label = strings.splitTunnelModeTitle,
                    choices = listOf(
                        SplitTunnelMode.Exclude to strings.splitTunnelModeExclude,
                        SplitTunnelMode.Include to strings.splitTunnelModeInclude,
                    ),
                    selected = appListMode,
                    onSelected = { appListMode = it },
                )
                SettingsCaption(
                    text = if (appListMode == SplitTunnelMode.Include) {
                        strings.splitTunnelIncludedSummary
                    } else {
                        strings.splitTunnelSelectedSummary
                    },
                )
                SelectableAppPicker(
                    searchLabel = strings.splitTunnelSearchLabel,
                    noAppsText = strings.splitTunnelNoApps,
                    onlySelectedLabel = strings.splitTunnelOnlySelected,
                    apps = state.splitTunnelApps,
                    selectedPackages = selectedPackages,
                    onAppToggle = { packageName, selected ->
                        onSplitTunnelAppToggle(appListMode, packageName, selected)
                    },
                )
            }
        }
        if (showIncludePrepDialog) {
            PlexusAlertDialog(
                onDismissRequest = { showIncludePrepDialog = false },
                confirmButton = {
                    TextButton(onClick = {
                        showIncludePrepDialog = false
                        includeDomainEditTrigger += 1
                    }) {
                        Text(text = strings.splitTunnelIncludePrepDomains)
                    }
                },
                dismissButton = {
                    TextButton(onClick = {
                        showIncludePrepDialog = false
                        appListMode = SplitTunnelMode.Include
                    }) {
                        Text(text = strings.splitTunnelIncludePrepApps)
                    }
                },
                title = { Text(text = strings.splitTunnelIncludePrepTitle) },
                text = { Text(text = strings.splitTunnelIncludePrepBody) },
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
    allowlistSaveSuccess: Boolean,
    onAllowlistSave: (String) -> Unit,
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
                saveSuccess = allowlistSaveSuccess,
                signInHint = "",
                saveSuccessText = strings.countryPresetSaveSuccess,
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
                .verticalScroll(rememberScrollState())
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
                    color = colors.textPrimary,
                    fontSize = PlexusTypography.Title.fontSize,
                    lineHeight = PlexusTypography.Title.lineHeight,
                    fontWeight = FontWeight.SemiBold,
                )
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
    saveSuccess: Boolean,
    signInHint: String,
    saveSuccessText: String,
    saveErrorText: String,
    saveText: String,
    cancelText: String,
    onSave: (String) -> Unit,
    editTrigger: Int = 0,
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
    if (open) {
        PlexusAlertDialog(
            onDismissRequest = { open = false },
            confirmButton = {
                if (editable) {
                    TextButton(
                        enabled = !saving,
                        onClick = { onSave(draft) },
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
                    if (saveSuccess) {
                        Text(
                            text = saveSuccessText,
                            color = colors.accentPrimary,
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
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = plexusSemanticColors()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) },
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
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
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
    apps: List<SplitTunnelAppChoice>,
    selectedPackages: Set<String>,
    onAppToggle: (String, Boolean) -> Unit,
) {
    val colors = plexusSemanticColors()
    var query by remember { mutableStateOf("") }
    OutlinedTextField(
        value = query,
        onValueChange = { query = it },
        modifier = Modifier.fillMaxWidth(),
        label = { Text(searchLabel) },
        singleLine = true,
    )
    var onlySelected by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 36.dp)
            .clip(RoundedCornerShape(PlexusRadius.Control))
            .clickable { onlySelected = !onlySelected }
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = onlySelectedLabel,
            modifier = Modifier.weight(1f),
            color = colors.textPrimary,
            fontSize = PlexusTypography.BodySmall.fontSize,
            lineHeight = PlexusTypography.BodySmall.lineHeight,
        )
        Checkbox(
            checked = onlySelected,
            onCheckedChange = { onlySelected = it },
            colors = CheckboxDefaults.colors(checkedColor = colors.accentBrand),
        )
    }
    val matchingApps = apps.filter {
        (query.isBlank() || it.label.contains(query, ignoreCase = true) || it.packageName.contains(query, ignoreCase = true))
            && (!onlySelected || it.packageName in selectedPackages)
    }
    val visibleApps = orderSplitTunnelApps(matchingApps, selectedPackages)
    if (visibleApps.isEmpty()) {
        SettingsCaption(text = noAppsText)
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            visibleApps.forEach { app ->
                val excluded = app.packageName in selectedPackages
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .clip(RoundedCornerShape(PlexusRadius.Control))
                        .clickable { onAppToggle(app.packageName, !excluded) }
                        .padding(horizontal = 4.dp, vertical = 4.dp),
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
                    Text(
                        text = app.label,
                        modifier = Modifier.weight(1f),
                        color = colors.textPrimary,
                        fontSize = PlexusTypography.BodySmall.fontSize,
                        lineHeight = PlexusTypography.BodySmall.lineHeight,
                        maxLines = 1,
                    )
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
