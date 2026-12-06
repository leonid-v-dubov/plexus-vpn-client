package ing.plexus.vpn.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ing.plexus.design.PlexusRadius
import ing.plexus.design.PlexusTypography

@Composable
fun AppUpdateCard(
    state: AppUpdateUiState,
    strings: AppUpdateStrings,
    onPrimaryClick: () -> Unit,
    onCancelClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = plexusSemanticColors()
    val title = when (state.stage) {
        AppUpdateStage.Available -> strings.availableTitle.withVersion(state.version)
        AppUpdateStage.Downloading -> strings.downloadingTitle
        AppUpdateStage.Verifying -> strings.verifyingTitle
        AppUpdateStage.ReadyToInstall -> if (state.installPermissionRequired) strings.permissionTitle else strings.readyTitle
        AppUpdateStage.Failed -> strings.failedTitle
    }
    val body = when (state.stage) {
        AppUpdateStage.Available -> strings.availableBody.withVersion(state.version)
        AppUpdateStage.Downloading -> state.progressText
        AppUpdateStage.Verifying -> null
        AppUpdateStage.ReadyToInstall -> if (state.installPermissionRequired) strings.permissionBody else strings.readyBody.withVersion(state.version)
        AppUpdateStage.Failed -> strings.failedBody
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(PlexusRadius.Card),
        color = if (state.stage == AppUpdateStage.Failed) colors.errorTint else colors.surface,
        border = BorderStroke(
            1.dp,
            when (state.stage) {
                AppUpdateStage.Failed -> colors.error.copy(alpha = 0.55f)
                else -> colors.accentBrand.copy(alpha = 0.45f)
            },
        ),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = title,
                color = if (state.stage == AppUpdateStage.Failed) colors.error else colors.textPrimary,
                fontSize = PlexusTypography.BodySmall.fontSize,
                lineHeight = PlexusTypography.BodySmall.lineHeight,
                fontWeight = FontWeight.SemiBold,
            )
            body?.takeIf { it.isNotBlank() }?.let { bodyText ->
                Text(
                    text = bodyText,
                    color = colors.textMuted,
                    fontSize = PlexusTypography.Caption.fontSize,
                    lineHeight = PlexusTypography.Caption.lineHeight,
                )
            }
            if (state.stage == AppUpdateStage.Downloading) {
                val total = state.totalBytes?.takeIf { it > 0 }
                if (total != null) {
                    val fraction = (state.downloadedBytes.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(PlexusRadius.Pill))
                            .background(colors.surfaceRaised),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(fraction)
                                .height(4.dp)
                                .background(colors.accentBrand),
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End,
            ) {
                when (state.stage) {
                    AppUpdateStage.Available -> Button(onClick = onPrimaryClick) {
                        Text(strings.download)
                    }
                    AppUpdateStage.Downloading -> TextButton(onClick = onCancelClick) {
                        Text(strings.cancel)
                    }
                    AppUpdateStage.Verifying -> Unit
                    AppUpdateStage.ReadyToInstall -> Button(onClick = onPrimaryClick) {
                        Text(if (state.installPermissionRequired) strings.openSettings else strings.install)
                    }
                    AppUpdateStage.Failed -> Button(onClick = onPrimaryClick) {
                        Text(strings.retry)
                    }
                }
            }
        }
    }
}

private fun String.withVersion(version: String): String = replace("%1\$s", version)
