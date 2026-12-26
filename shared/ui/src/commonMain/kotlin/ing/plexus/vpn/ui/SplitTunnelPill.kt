package ing.plexus.vpn.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ing.plexus.design.PlexusRadius
import ing.plexus.design.PlexusTypography
import ing.plexus.vpn.core.domain.SplitTunnelMode

/** Compact always-visible split-tunnel status pill: one segment per contour
 * (apps, domains). An active contour renders its label bright with the mode
 * badge («except»/«only») and the contour icon tinted by direction — exclusion
 * amber, inclusion green; an inactive contour greys out and drops the badge.
 * The pill therefore distinguishes apps-only, domains-only, both-active and
 * fully-off at a glance while staying a single compact element. */
data class SplitTunnelPillState(
    val appsActive: Boolean,
    val appsMode: SplitTunnelMode,
    val domainsActive: Boolean,
    val domainsMode: SplitTunnelMode,
    val appsLabel: String,
    val domainsLabel: String,
    val excludeBadge: String,
    val includeBadge: String,
    val contentDescription: String,
)

@Composable
fun SplitTunnelPill(
    state: SplitTunnelPillState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = plexusSemanticColors()
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(PlexusRadius.Pill),
        color = colors.surfaceRaised,
        border = BorderStroke(1.dp, colors.border),
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = SplitPillIcons.Split,
                contentDescription = state.contentDescription,
                modifier = Modifier.size(14.dp),
                tint = colors.textMuted,
            )
            Spacer(modifier = Modifier.width(9.dp))
            SplitPillDivider()
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                SplitTunnelContourItem(
                    icon = SplitPillIcons.Apps,
                    label = state.appsLabel,
                    active = state.appsActive,
                    mode = state.appsMode,
                    excludeBadge = state.excludeBadge,
                    includeBadge = state.includeBadge,
                )
            }
            SplitPillDivider()
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                SplitTunnelContourItem(
                    icon = SplitPillIcons.Globe,
                    label = state.domainsLabel,
                    active = state.domainsActive,
                    mode = state.domainsMode,
                    excludeBadge = state.excludeBadge,
                    includeBadge = state.includeBadge,
                )
            }
        }
    }
}

@Composable
private fun SplitPillDivider() {
    val colors = plexusSemanticColors()
    Box(
        modifier = Modifier
            .width(1.dp)
            .height(13.dp)
            .background(colors.borderStrong.copy(alpha = 0.55f)),
    )
}

@Composable
private fun SplitTunnelContourItem(
    icon: ImageVector,
    label: String,
    active: Boolean,
    mode: SplitTunnelMode,
    excludeBadge: String,
    includeBadge: String,
) {
    val colors = plexusSemanticColors()
    val iconTint = when {
        !active -> colors.textMuted.copy(alpha = 0.5f)
        mode == SplitTunnelMode.Include -> colors.success
        else -> colors.warning
    }
    val labelColor = if (active) colors.textPrimary else colors.textMuted.copy(alpha = 0.65f)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(13.dp),
            tint = iconTint,
        )
        Text(
            text = label,
            color = labelColor,
            fontSize = PlexusTypography.Label.fontSize,
            lineHeight = PlexusTypography.Label.lineHeight,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (active) {
            val include = mode == SplitTunnelMode.Include
            val badgeColor = if (include) colors.success else colors.warning
            Box(
                modifier = Modifier
                    .background(badgeColor.copy(alpha = 0.14f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            ) {
                Text(
                    text = if (include) includeBadge else excludeBadge,
                    color = badgeColor,
                    fontSize = 9.5.sp,
                    lineHeight = 11.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Lucide-style stroke glyphs (24dp viewport, stroke width 2) matching the
 * contour iconography of the settings surface: the branch glyph for split
 * tunneling itself, a four-tile grid for applications and a globe for
 * domains. Material iconography has no equivalents, so the paths mirror the
 * lucide originals as stroke-only vectors. */
private object SplitPillIcons {
    val Split: ImageVector by lazy {
        ImageVector.Builder(
            name = "Split",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            // circle cx=18 cy=18 r=3, circle cx=6 cy=6 r=3, path M6 21V9a9 9 0 0 0 9 9
            moveTo(15f, 18f)
            arcToRelative(3f, 3f, 0f, false, false, 6f, 0f)
            arcToRelative(3f, 3f, 0f, false, false, -6f, 0f)
            moveTo(3f, 6f)
            arcToRelative(3f, 3f, 0f, false, false, 6f, 0f)
            arcToRelative(3f, 3f, 0f, false, false, -6f, 0f)
            moveTo(6f, 21f)
            verticalLineTo(9f)
            arcToRelative(9f, 9f, 0f, false, false, 9f, 9f)
        }.build()
    }

    val Apps: ImageVector by lazy {
        ImageVector.Builder(
            name = "Apps",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            // four rounded rects (x,y in {3,14}, 7x7, rx=1)
            val origins = listOf(3f to 3f, 14f to 3f, 14f to 14f, 3f to 14f)
            for ((x, y) in origins) {
                moveTo(x + 1f, y)
                horizontalLineTo(x + 6f)
                arcToRelative(1f, 1f, 0f, false, true, 1f, 1f)
                verticalLineTo(y + 6f)
                arcToRelative(1f, 1f, 0f, false, true, -1f, 1f)
                horizontalLineTo(x + 1f)
                arcToRelative(1f, 1f, 0f, false, true, -1f, -1f)
                verticalLineTo(y + 1f)
                arcToRelative(1f, 1f, 0f, false, true, 1f, -1f)
                close()
            }
        }.build()
    }

    val Globe: ImageVector by lazy {
        ImageVector.Builder(
            name = "Globe",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            // circle cx=12 cy=12 r=10
            moveTo(2f, 12f)
            arcToRelative(10f, 10f, 0f, false, false, 20f, 0f)
            arcToRelative(10f, 10f, 0f, false, false, -20f, 0f)
            // horizontal equator line
            moveTo(2f, 12f)
            horizontalLineTo(22f)
            // meridian ellipse: M12 2a15.3 15.3 0 0 1 4 10a15.3 15.3 0 0 1-4 10a15.3 15.3 0 0 1-4-10a15.3 15.3 0 0 1 4-10z
            moveTo(12f, 2f)
            arcToRelative(15.3f, 15.3f, 0f, false, true, 4f, 10f)
            arcToRelative(15.3f, 15.3f, 0f, false, true, -4f, 10f)
            arcToRelative(15.3f, 15.3f, 0f, false, true, -4f, -10f)
            arcToRelative(15.3f, 15.3f, 0f, false, true, 4f, -10f)
            close()
        }.build()
    }
}
