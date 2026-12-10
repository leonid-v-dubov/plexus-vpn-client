package ing.plexus.vpn.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ing.plexus.design.PlexusRadius
import ing.plexus.design.PlexusTypography

@Composable
fun FeedbackSettingsScreen(
    strings: SettingsScreenStrings,
    state: FeedbackUiState,
    onBack: () -> Unit,
    onTextChange: (String) -> Unit,
    onAttachDiagnosticsChange: (Boolean) -> Unit,
    onAddScreenshots: () -> Unit,
    onRemoveScreenshot: (String) -> Unit,
    onSend: () -> Unit,
    onSignIn: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsScaffold(
        title = strings.feedbackTitle,
        backContentDescription = strings.back,
        onBack = onBack,
        modifier = modifier,
    ) {
        if (state.sent) {
            SettingsSection(title = null) {
                Text(
                    text = strings.feedbackSentTitle,
                    color = plexusSemanticColors().textPrimary,
                    fontSize = PlexusTypography.BodySmall.fontSize,
                    lineHeight = PlexusTypography.BodySmall.lineHeight,
                    fontWeight = FontWeight.SemiBold,
                )
                SettingsCaption(text = strings.feedbackSentBody)
            }
        } else {
            SettingsSection(title = null) {
                Text(
                    text = strings.feedbackInputLabel,
                    color = plexusSemanticColors().textPrimary,
                    fontSize = PlexusTypography.BodySmall.fontSize,
                    lineHeight = PlexusTypography.BodySmall.lineHeight,
                    fontWeight = FontWeight.SemiBold,
                )
                OutlinedTextField(
                    value = state.text,
                    onValueChange = onTextChange,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !state.sending,
                    placeholder = {
                        Text(strings.feedbackInputPlaceholder)
                    },
                    minLines = 6,
                    maxLines = 10,
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = strings.feedbackScreenshotsTitle,
                        color = plexusSemanticColors().textPrimary,
                        fontSize = PlexusTypography.BodySmall.fontSize,
                        lineHeight = PlexusTypography.BodySmall.lineHeight,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = strings.feedbackScreenshotsDescription,
                        color = plexusSemanticColors().textMuted,
                        fontSize = PlexusTypography.Caption.fontSize,
                        lineHeight = PlexusTypography.Caption.lineHeight,
                    )
                    state.screenshots.forEach { screenshot ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (screenshot.preview != null) {
                                Image(
                                    bitmap = screenshot.preview,
                                    contentDescription = null,
                                    modifier = Modifier
                                        .padding(end = 8.dp)
                                        .size(48.dp)
                                        .clip(RoundedCornerShape(PlexusRadius.Control)),
                                )
                            }
                            Text(
                                text = screenshot.name,
                                modifier = Modifier.weight(1f),
                                color = plexusSemanticColors().textPrimary,
                                fontSize = PlexusTypography.Caption.fontSize,
                                lineHeight = PlexusTypography.Caption.lineHeight,
                                maxLines = 1,
                            )
                            TextButton(
                                onClick = { onRemoveScreenshot(screenshot.id) },
                                enabled = !state.sending,
                            ) {
                                Text(strings.feedbackRemoveScreenshot)
                            }
                        }
                    }
                    OutlinedButton(
                        onClick = onAddScreenshots,
                        enabled = !state.sending && state.screenshots.size < 5,
                    ) {
                        Text(strings.feedbackAddScreenshots)
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = state.attachDiagnostics,
                            enabled = !state.sending,
                            role = Role.Checkbox,
                            onValueChange = onAttachDiagnosticsChange,
                        ),
                    verticalAlignment = Alignment.Top,
                ) {
                    Checkbox(
                        checked = state.attachDiagnostics,
                        onCheckedChange = null,
                        enabled = !state.sending,
                        colors = CheckboxDefaults.colors(checkedColor = plexusSemanticColors().accentBrand),
                    )
                    Column(
                        modifier = Modifier.padding(start = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = strings.feedbackAttachDiagnostics,
                            color = plexusSemanticColors().textPrimary,
                            fontSize = PlexusTypography.BodySmall.fontSize,
                            lineHeight = PlexusTypography.BodySmall.lineHeight,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = strings.feedbackAttachDiagnosticsDescription,
                            color = plexusSemanticColors().textMuted,
                            fontSize = PlexusTypography.Caption.fontSize,
                            lineHeight = PlexusTypography.Caption.lineHeight,
                        )
                    }
                }
                if (!state.authenticated) {
                    Text(
                        text = strings.feedbackSignInRequired,
                        color = plexusSemanticColors().warning,
                        fontSize = PlexusTypography.Caption.fontSize,
                        lineHeight = PlexusTypography.Caption.lineHeight,
                    )
                    TextButton(onClick = onSignIn, enabled = !state.sending) {
                        Text(strings.feedbackSignInAction)
                    }
                }
                when (state.error) {
                    FeedbackSendError.Network -> FeedbackErrorText(strings.feedbackErrorNetwork)
                    FeedbackSendError.RateLimited -> FeedbackErrorText(strings.feedbackErrorRateLimited)
                    FeedbackSendError.SignInRequired -> {
                        if (state.authenticated) FeedbackErrorText(strings.feedbackSignInRequired)
                    }
                    null -> Unit
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    Button(
                        onClick = onSend,
                        enabled = state.authenticated && state.text.isNotBlank() && !state.sending,
                    ) {
                        Text(if (state.sending) strings.feedbackSending else strings.feedbackSend)
                    }
                }
            }
        }
    }
}

@Composable
private fun FeedbackErrorText(text: String) {
    Text(
        text = text,
        color = plexusSemanticColors().error,
        fontSize = PlexusTypography.Caption.fontSize,
        lineHeight = PlexusTypography.Caption.lineHeight,
    )
}
