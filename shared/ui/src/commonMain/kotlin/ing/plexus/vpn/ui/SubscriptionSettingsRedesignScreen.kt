package ing.plexus.vpn.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ing.plexus.design.PlexusRadius
import ing.plexus.design.PlexusTypography

@Composable
internal fun SubscriptionSettingsRedesignScreen(
    strings: SettingsScreenStrings,
    state: SubscriptionSettingsUiState,
    onBack: () -> Unit,
    onEditorVisibilityChange: (Boolean) -> Unit,
    onImportSubscription: (String) -> Unit,
    onDeleteSubscription: () -> Unit,
    onCopySubscriptionUrl: () -> Unit,
    onProvisionSubscription: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val clipboard = LocalClipboardManager.current
    var subscriptionInput by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmProvision by remember { mutableStateOf(false) }
    val busy = state.importing || state.provisioning

    SettingsScaffold(
        title = strings.subscriptionTitle,
        backContentDescription = strings.back,
        onBack = onBack,
        modifier = modifier,
    ) {
        SubscriptionOverviewCard(strings = strings, state = state)

        if (!state.editorVisible) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SubscriptionActionButton(
                    text = when {
                        state.provisioning -> strings.provisioningInProgress
                        state.installed -> strings.getNewConfiguration
                        else -> strings.getConfiguration
                    },
                    onClick = {
                        if (state.installed) confirmProvision = true else onProvisionSubscription()
                    },
                    enabled = !busy,
                    primary = true,
                )
                SubscriptionActionButton(
                    text = if (state.installed) strings.changeSubscription else strings.addSubscription,
                    onClick = { onEditorVisibilityChange(true) },
                    enabled = !busy,
                )
                if (state.installed) {
                    // The URL is the portable credential for other clients
                    // (Windows, iOS); copying is a deliberate user export.
                    SubscriptionActionButton(
                        text = strings.copySubscriptionUrl,
                        onClick = onCopySubscriptionUrl,
                        enabled = !busy,
                    )
                    SubscriptionActionButton(
                        text = strings.deleteSubscription,
                        onClick = { confirmDelete = true },
                        enabled = !busy,
                        danger = true,
                    )
                }
            }
        }

        if (state.editorVisible) {
            SubscriptionEditorCard(
                title = strings.subscriptionInputTitle,
                urlLabel = strings.subscriptionUrlLabel,
                paste = strings.paste,
                cancel = strings.cancel,
                submit = when {
                    state.importing -> strings.importing
                    state.installed -> strings.saveSubscription
                    else -> strings.addSubscription
                },
                value = subscriptionInput,
                importing = state.importing,
                onValueChange = { subscriptionInput = it },
                onPaste = { subscriptionInput = clipboard.getText()?.text.orEmpty() },
                onCancel = { onEditorVisibilityChange(false) },
                onSubmit = { onImportSubscription(subscriptionInput) },
            )
        }

        state.errorMessage?.takeIf { it.isNotBlank() }?.let { error ->
            Text(
                text = error,
                color = plexusSemanticColors().error,
                fontSize = PlexusTypography.Caption.fontSize,
                lineHeight = PlexusTypography.Caption.lineHeight,
            )
        }
    }

    if (confirmProvision) {
        AlertDialog(
            onDismissRequest = { confirmProvision = false },
            title = { Text(strings.provisionReplaceTitle) },
            text = { Text(strings.provisionReplaceBody) },
            confirmButton = {
                TextButton(onClick = {
                    confirmProvision = false
                    onProvisionSubscription()
                }) { Text(strings.getConfiguration) }
            },
            dismissButton = {
                TextButton(onClick = { confirmProvision = false }) { Text(strings.cancel) }
            },
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(strings.deleteSubscriptionConfirmTitle) },
            text = { Text(strings.deleteSubscriptionConfirmBody) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onDeleteSubscription()
                }) { Text(strings.deleteSubscription, color = plexusSemanticColors().error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(strings.cancel) }
            },
        )
    }
}

@Composable
private fun SubscriptionOverviewCard(
    strings: SettingsScreenStrings,
    state: SubscriptionSettingsUiState,
) {
    val colors = plexusSemanticColors()
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = colors.surfaceRaised,
        border = BorderStroke(1.dp, colors.border),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (!state.installed) {
                Text(
                    text = strings.noSubscription,
                    color = colors.textMuted,
                    fontSize = PlexusTypography.BodySmall.fontSize,
                    lineHeight = PlexusTypography.BodySmall.lineHeight,
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = state.title ?: strings.subscriptionTitle,
                            color = colors.textPrimary,
                            fontSize = PlexusTypography.Title.fontSize,
                            lineHeight = PlexusTypography.Title.lineHeight,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                        state.endpointCountText?.let { endpointCount ->
                            Surface(
                                shape = RoundedCornerShape(PlexusRadius.Pill),
                                color = colors.warning.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, colors.warning.copy(alpha = 0.35f)),
                            ) {
                                Text(
                                    text = endpointCount,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                                    color = colors.warning,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = PlexusTypography.Caption.fontSize,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    ActiveSubscriptionBadge(text = strings.subscriptionActivePill)
                }

                state.quota?.let { SubscriptionQuotaBox(quota = it) }

                if (state.metaItems.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        state.metaItems.forEach { item ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = item.label,
                                    color = colors.textMuted,
                                    fontSize = PlexusTypography.BodySmall.fontSize,
                                    lineHeight = PlexusTypography.BodySmall.lineHeight,
                                    maxLines = 1,
                                )
                                Text(
                                    text = item.value,
                                    color = colors.textPrimary,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = PlexusTypography.Label.fontSize,
                                    lineHeight = PlexusTypography.Label.lineHeight,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }

                state.autoRefreshNote?.takeIf { it.isNotBlank() }?.let { note ->
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(colors.border),
                        )
                        Text(
                            text = note,
                            color = colors.textMuted.copy(alpha = 0.78f),
                            fontSize = PlexusTypography.Caption.fontSize,
                            lineHeight = PlexusTypography.Caption.lineHeight,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ActiveSubscriptionBadge(text: String) {
    val colors = plexusSemanticColors()
    Surface(shape = RoundedCornerShape(PlexusRadius.Pill), color = colors.success.copy(alpha = 0.12f)) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.size(6.dp).background(colors.success, CircleShape))
            Text(
                text = text,
                color = colors.success,
                fontFamily = FontFamily.Monospace,
                fontSize = PlexusTypography.Caption.fontSize,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun SubscriptionQuotaBox(quota: SubscriptionQuotaUiState) {
    val colors = plexusSemanticColors()
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(PlexusRadius.Card),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.border),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 13.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = quota.label,
                    color = colors.textMuted,
                    fontSize = PlexusTypography.Label.fontSize,
                    lineHeight = PlexusTypography.Label.lineHeight,
                    maxLines = 1,
                )
                quota.percentText?.let {
                    Text(
                        text = it,
                        color = colors.warning,
                        fontFamily = FontFamily.Monospace,
                        fontSize = PlexusTypography.Caption.fontSize,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
            Text(
                text = quota.value,
                color = colors.textPrimary,
                fontFamily = FontFamily.Monospace,
                fontSize = PlexusTypography.BodySmall.fontSize,
                lineHeight = PlexusTypography.BodySmall.lineHeight,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
            quota.progress?.coerceIn(0f, 1f)?.let { progress ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(7.dp)
                        .background(colors.textPrimary.copy(alpha = 0.07f), RoundedCornerShape(PlexusRadius.Pill)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(progress)
                            .fillMaxHeight()
                            .background(
                                Brush.horizontalGradient(listOf(colors.warning, Color(0xFFFB923C))),
                                RoundedCornerShape(PlexusRadius.Pill),
                            ),
                    )
                }
            }
            quota.note?.takeIf { it.isNotBlank() }?.let {
                Text(
                    text = it,
                    color = colors.textMuted,
                    fontSize = PlexusTypography.Caption.fontSize,
                    lineHeight = PlexusTypography.Caption.lineHeight,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun SubscriptionEditorCard(
    title: String,
    urlLabel: String,
    paste: String,
    cancel: String,
    submit: String,
    value: String,
    importing: Boolean,
    onValueChange: (String) -> Unit,
    onPaste: () -> Unit,
    onCancel: () -> Unit,
    onSubmit: () -> Unit,
) {
    val colors = plexusSemanticColors()
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = colors.surfaceRaised,
        border = BorderStroke(1.dp, colors.border),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = title,
                color = colors.textPrimary,
                fontSize = PlexusTypography.BodySmall.fontSize,
                lineHeight = PlexusTypography.BodySmall.lineHeight,
                fontWeight = FontWeight.SemiBold,
            )
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text(urlLabel) },
                singleLine = true,
                enabled = !importing,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onPaste, enabled = !importing) { Text(paste) }
                TextButton(onClick = onCancel, enabled = !importing) { Text(cancel) }
                Button(onClick = onSubmit, enabled = value.isNotBlank() && !importing) { Text(submit) }
            }
        }
    }
}

@Composable
private fun SubscriptionActionButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean,
    primary: Boolean = false,
    danger: Boolean = false,
) {
    val colors = plexusSemanticColors()
    val container = when {
        primary -> colors.warning
        danger -> Color.Transparent
        else -> colors.surfaceRaised
    }
    val content = when {
        primary -> Color(0xFF090A0F)
        danger -> colors.error
        else -> colors.textPrimary
    }
    val borderColor = when {
        primary -> Color.Transparent
        danger -> colors.error.copy(alpha = 0.35f)
        else -> colors.borderStrong
    }
    Surface(
        modifier = Modifier.fillMaxWidth().graphicsLayer(alpha = if (enabled) 1f else 0.55f),
        shape = RoundedCornerShape(13.dp),
        color = container,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Box(
            modifier = Modifier
                .clickable(enabled = enabled, onClick = onClick)
                .heightIn(min = if (danger) 44.dp else 46.dp)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                color = content,
                fontSize = PlexusTypography.Button.fontSize,
                lineHeight = PlexusTypography.Button.lineHeight,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}
