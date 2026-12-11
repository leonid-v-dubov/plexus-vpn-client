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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ing.plexus.design.PlexusRadius
import ing.plexus.design.PlexusTypography

/** Compact single-row update banner: a short title, an optional inline progress
 *  line and one action. It is meant to live inside a fixed-height slot so the
 *  connect layout never shifts when an update appears or finishes. */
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
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(PlexusRadius.Control),
        color = if (state.stage == AppUpdateStage.Failed) colors.errorTint else colors.surface,
        border = BorderStroke(
            1.dp,
            when (state.stage) {
                AppUpdateStage.Failed -> colors.error.copy(alpha = 0.55f)
                else -> colors.accentBrand.copy(alpha = 0.45f)
            },
        ),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = title,
                    color = if (state.stage == AppUpdateStage.Failed) colors.error else colors.textPrimary,
                    fontSize = PlexusTypography.Caption.fontSize,
                    lineHeight = PlexusTypography.Caption.lineHeight,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                when (state.stage) {
                    AppUpdateStage.Downloading -> {
                        val total = state.totalBytes?.takeIf { it > 0 }
                        if (total != null) {
                            val fraction = (state.downloadedBytes.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(3.dp)
                                    .clip(RoundedCornerShape(PlexusRadius.Pill))
                                    .background(colors.surfaceRaised),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(fraction)
                                        .height(3.dp)
                                        .background(colors.accentBrand),
                                )
                            }
                        } else {
                            state.progressText?.takeIf { it.isNotBlank() }?.let { progress ->
                                Text(
                                    text = progress,
                                    color = colors.textMuted,
                                    fontSize = PlexusTypography.Caption.fontSize,
                                    lineHeight = PlexusTypography.Caption.lineHeight,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    AppUpdateStage.Verifying -> CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        color = colors.accentBrand,
                        strokeWidth = 2.dp,
                    )
                    else -> Unit
                }
            }
            when (state.stage) {
                AppUpdateStage.Available -> TextButton(onClick = onPrimaryClick) {
                    Text(strings.download, maxLines = 1)
                }
                AppUpdateStage.Downloading -> TextButton(onClick = onCancelClick) {
                    Text(strings.cancel, maxLines = 1)
                }
                AppUpdateStage.Verifying -> Unit
                AppUpdateStage.ReadyToInstall -> TextButton(onClick = onPrimaryClick) {
                    Text(
                        if (state.installPermissionRequired) strings.openSettings else strings.install,
                        maxLines = 1,
                    )
                }
                AppUpdateStage.Failed -> TextButton(onClick = onPrimaryClick) {
                    Text(strings.retry, maxLines = 1)
                }
            }
        }
    }
}

private fun String.withVersion(version: String): String = replace("%1\$s", version)
