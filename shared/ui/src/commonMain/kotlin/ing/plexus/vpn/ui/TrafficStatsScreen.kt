package ing.plexus.vpn.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ing.plexus.design.PlexusRadius
import ing.plexus.design.PlexusTypography
import ing.plexus.vpn.core.control.TrafficBucket
import ing.plexus.vpn.core.control.TrafficBucketTotals
import ing.plexus.vpn.core.control.TrafficBuckets
import ing.plexus.vpn.core.control.TrafficGranularity

data class TrafficStatsStrings(
    val title: String,
    val back: String,
    val vpnLabel: String,
    val bypassLabel: String,
    val emptyText: String,
    val periodDay: String,
    val periodMonth: String,
    val periodQuarter: String,
    val periodAll: String,
    val erase: String,
    val eraseConfirmTitle: String,
    val eraseConfirmBody: String,
    val eraseConfirmAction: String,
    val cancel: String,
)

enum class TrafficPeriod { Day, Month, Quarter, All }

/** Full traffic-consumption statistics page. Rendered landscape on phones:
 *  the wide chart surface is the whole point of the page. All aggregation is
 *  derived from the local bucket rows; nothing here ever leaves the device. */
@Composable
fun TrafficStatsScreen(
    strings: TrafficStatsStrings,
    quarterHours: List<TrafficBucket>,
    days: List<TrafficBucket>,
    months: List<TrafficBucket>,
    nowEpochSec: Long,
    formatBytes: (Long) -> String,
    onBack: () -> Unit,
    onErase: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = plexusSemanticColors()
    var period by remember { mutableStateOf(TrafficPeriod.Day) }
    var eraseConfirm by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .safeDrawingPadding()
                .widthIn(max = 960.dp)
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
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
                        contentDescription = strings.back,
                        tint = colors.textPrimary,
                    )
                }
                Text(
                    text = strings.title,
                    modifier = Modifier.weight(1f),
                    color = colors.textPrimary,
                    fontSize = PlexusTypography.Title.fontSize,
                    lineHeight = PlexusTypography.Title.lineHeight,
                    fontWeight = FontWeight.SemiBold,
                )
                TextButton(onClick = { eraseConfirm = true }) {
                    Text(text = strings.erase, color = colors.error)
                }
            }
            TrafficPeriodSelector(
                strings = strings,
                selected = period,
                onSelect = { period = it },
                modifier = Modifier.padding(top = 4.dp),
            )
            val windowed = remember(period, quarterHours, days, months, nowEpochSec) {
                trafficChartWindow(period, quarterHours, days, months, nowEpochSec)
            }
            val hasData = windowed.bars.any { it.proxyBytes + it.bypassBytes > 0L }
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(vertical = 10.dp),
                shape = RoundedCornerShape(PlexusRadius.Card),
                color = colors.surfaceRaised,
                border = BorderStroke(1.dp, colors.borderStrong.copy(alpha = 0.45f)),
            ) {
                if (hasData) {
                    TrafficStackedBarChart(
                        bars = windowed.bars,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                    )
                } else {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = strings.emptyText,
                            color = colors.textMuted,
                            fontSize = PlexusTypography.Caption.fontSize,
                            lineHeight = PlexusTypography.Caption.lineHeight,
                        )
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                TrafficLegendEntry(
                    color = colors.accentPrimary,
                    label = strings.vpnLabel,
                    value = formatBytes(windowed.proxyTotal),
                )
                TrafficLegendEntry(
                    color = colors.warning,
                    label = strings.bypassLabel,
                    value = formatBytes(windowed.bypassTotal),
                )
            }
        }
    }
    if (eraseConfirm) {
        AlertDialog(
            onDismissRequest = { eraseConfirm = false },
            title = { Text(strings.eraseConfirmTitle) },
            text = { Text(strings.eraseConfirmBody) },
            confirmButton = {
                TextButton(onClick = {
                    eraseConfirm = false
                    onErase()
                }) {
                    Text(text = strings.eraseConfirmAction, color = colors.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { eraseConfirm = false }) {
                    Text(text = strings.cancel)
                }
            },
        )
    }
}

@Composable
private fun TrafficPeriodSelector(
    strings: TrafficStatsStrings,
    selected: TrafficPeriod,
    onSelect: (TrafficPeriod) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = plexusSemanticColors()
    Row(modifier = modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TrafficPeriodChip(strings.periodDay, selected == TrafficPeriod.Day) { onSelect(TrafficPeriod.Day) }
        TrafficPeriodChip(strings.periodMonth, selected == TrafficPeriod.Month) { onSelect(TrafficPeriod.Month) }
        TrafficPeriodChip(strings.periodQuarter, selected == TrafficPeriod.Quarter) { onSelect(TrafficPeriod.Quarter) }
        TrafficPeriodChip(strings.periodAll, selected == TrafficPeriod.All) { onSelect(TrafficPeriod.All) }
    }
}

@Composable
private fun TrafficPeriodChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = plexusSemanticColors()
    Surface(
        shape = RoundedCornerShape(PlexusRadius.Control),
        color = if (selected) colors.elementHover else colors.surface,
        border = BorderStroke(1.dp, if (selected) colors.accentBrand else colors.borderStrong.copy(alpha = 0.5f)),
        onClick = onClick,
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            color = if (selected) colors.textPrimary else colors.textMuted,
            fontSize = PlexusTypography.Caption.fontSize,
            lineHeight = PlexusTypography.Caption.lineHeight,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

private data class TrafficChartWindow(
    val bars: List<TrafficChartBar>,
    val proxyTotal: Long,
    val bypassTotal: Long,
)

private const val DaySec = 86_400L

private fun trafficChartWindow(
    period: TrafficPeriod,
    quarterHours: List<TrafficBucket>,
    days: List<TrafficBucket>,
    months: List<TrafficBucket>,
    nowEpochSec: Long,
): TrafficChartWindow {
    val (windowSec, barCount) = when (period) {
        TrafficPeriod.Day -> DaySec to 24
        TrafficPeriod.Month -> 30 * DaySec to 30
        TrafficPeriod.Quarter -> 90 * DaySec to 45
        TrafficPeriod.All -> 0L to 24
    }
    val allRows = (quarterHours + days + months).sortedBy { it.startEpochSec }
    val startSec = when (period) {
        TrafficPeriod.All -> allRows.firstOrNull()?.startEpochSec ?: (nowEpochSec - DaySec)
        else -> nowEpochSec - windowSec
    }
    val inWindowRows = allRows.filter { it.startEpochSec + bucketSpanSec(it) > startSec }
    val totalsBars = TrafficBuckets.toChartBars(
        buckets = inWindowRows,
        startEpochSec = startSec,
        endEpochSec = nowEpochSec,
        barCount = barCount,
    )
    val inWindow = inWindowRows.fold(TrafficBucketTotals()) { acc, bucket -> acc + bucket.totals }
    return TrafficChartWindow(
        bars = totalsBars.map { TrafficChartBar(proxyBytes = it.proxyTotal, bypassBytes = it.bypassTotal) },
        proxyTotal = inWindow.proxyTotal,
        bypassTotal = inWindow.bypassTotal,
    )
}

private fun bucketSpanSec(bucket: TrafficBucket): Long = when (bucket.granularity) {
    TrafficGranularity.QuarterHour -> TrafficBuckets.QuarterHourSec
    TrafficGranularity.Day -> DaySec
    TrafficGranularity.Month -> 31L * DaySec
}
