package ing.plexus.vpn.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import ing.plexus.design.PlexusRadius
import ing.plexus.design.PlexusTypography

/** Drop-in replacement for the material AlertDialog rendered in the Plexus
 *  design language: the same rounded card surface and hairline border the
 *  settings and speed-test surfaces use, never the system-looking material
 *  container. Title and body slots inherit Plexus text styling, so callers
 *  can keep plain Text composables. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlexusAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
) {
    val colors = plexusSemanticColors()
    Dialog(onDismissRequest = onDismissRequest) {
        Surface(
            modifier = modifier
                .widthIn(max = 420.dp)
                .heightIn(max = 560.dp),
            shape = RoundedCornerShape(PlexusRadius.Card),
            color = colors.surface,
            border = BorderStroke(1.dp, colors.borderStrong),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (title != null) {
                    ProvideTextStyle(
                        TextStyle(
                            color = colors.textPrimary,
                            fontSize = PlexusTypography.BodySmall.fontSize,
                            lineHeight = PlexusTypography.BodySmall.lineHeight,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    ) {
                        title()
                    }
                }
                if (text != null) {
                    Column(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        ProvideTextStyle(
                            TextStyle(
                                color = colors.textMuted,
                                fontSize = PlexusTypography.Caption.fontSize,
                                lineHeight = PlexusTypography.Caption.lineHeight,
                            ),
                        ) {
                            text()
                        }
                    }
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    dismissButton?.invoke()
                    confirmButton()
                }
            }
        }
    }
}
