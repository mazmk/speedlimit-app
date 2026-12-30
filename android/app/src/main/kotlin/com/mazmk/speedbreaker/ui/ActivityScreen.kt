package com.mazmk.speedbreaker.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mazmk.speedbreaker.AppViewModel
import com.mazmk.speedbreaker.InstalledApp
import com.mazmk.speedbreaker.R
import com.mazmk.speedbreaker.core.Speed
import com.mazmk.speedbreaker.core.SpeedUnit
import com.mazmk.speedbreaker.data.AppUsage
import com.mazmk.speedbreaker.data.UsageStore
import com.mazmk.speedbreaker.networking.EngineState
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.delay

private enum class Period(val label: Int, val days: Int) {
    TODAY(R.string.today, 1),
    WEEK(R.string.last_7_days, 7),
    MONTH(R.string.last_30_days, 30),
}

private const val MAX_LIVE_APPS = 5

@Composable
fun ActivityScreen(viewModel: AppViewModel) {
    val config by viewModel.store.config.collectAsStateWithLifecycle()
    val state by EngineState.current.collectAsStateWithLifecycle()
    val apps by viewModel.apps.collectAsStateWithLifecycle()
    var period by rememberSaveable { mutableStateOf(Period.TODAY) }
    var selected by rememberSaveable(period) { mutableStateOf<Int?>(null) }

    val zone = ZoneId.systemDefault()
    val today by produceState(LocalDate.now(zone)) {
        while (true) {
            value = LocalDate.now(zone)
            delay(60_000)
        }
    }
    val fromHour = remember(today, period) {
        val start = today.minusDays(period.days - 1L).atStartOfDay(zone).toInstant()
        UsageStore.hourOf(start.toEpochMilli())
    }
    val byApp by remember(fromHour) { viewModel.usage.byApp(fromHour) }
        .collectAsStateWithLifecycle(null)
    val byHour by remember(fromHour) { viewModel.usage.byHour(fromHour) }
        .collectAsStateWithLifecycle(emptyList())
    val columns = remember(byHour, today, period) {
        if (period == Period.TODAY) {
            hourColumns(byHour, today, zone)
        } else {
            dayColumns(byHour, today, period.days, zone)
        }
    }

    Screen(stringResource(R.string.activity)) {
        item { LiveApps(state, apps.orEmpty(), config.unit) }
        item {
            Section(stringResource(R.string.data_used)) {
                Choice(Period.entries.map { it to it.label }, period) { period = it }
                val shown = selected?.let(columns::getOrNull)
                val label = shown?.let { columnLabel(it, period) } ?: stringResource(R.string.total)
                val down = shown?.down ?: columns.sumOf { it.down }
                val up = shown?.up ?: columns.sumOf { it.up }
                Column {
                    Text(
                        label,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(
                        Speed.formatBytes(down + up),
                        maxLines = 1,
                        style = NumberStyle.copy(fontSize = 44.sp, lineHeight = 48.sp),
                    )
                    Secondary(bytesText(down, up))
                }
                val dates = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
                val times = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
                val hours = period == Period.TODAY
                UsageChart(
                    columns, selected,
                    startLabel = columns.first().start.format(if (hours) times else dates),
                    endLabel = columns.last().start.format(if (hours) times else dates),
                ) { selected = it }
                TrafficLegend()
                Secondary(stringResource(R.string.usage_explained, UsageStore.DAYS.toInt() - 1))
            }
        }
        val usage = byApp
        if (usage != null && usage.isNotEmpty()) {
            item {
                SectionTitle(stringResource(R.string.by_app), Modifier.padding(4.dp, 8.dp, 4.dp, 0.dp))
            }
            val biggest = usage.first().let { it.down + it.up }
            items(usage.size, key = { usage[it].app }) { index ->
                UsageRow(usage[index], biggest, apps.orEmpty())
            }
        }
    }
}

private fun columnLabel(column: Column, period: Period): String {
    if (period != Period.TODAY) {
        return column.start.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
    }
    val times = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
    return column.start.format(times) + " – " + column.start.plusHours(1).format(times)
}

/** The apps that move the most data at this moment. */
@Composable
private fun LiveApps(state: EngineState, apps: List<InstalledApp>, unit: SpeedUnit) {
    Section(stringResource(R.string.right_now)) {
        if (!state.isRunning) {
            Secondary(stringResource(R.string.live_off))
            return@Section
        }
        val busy = state.apps.filterValues { it.downSpeed + it.upSpeed > 0 }.toList()
            .sortedByDescending { it.second.downSpeed + it.second.upSpeed }.take(MAX_LIVE_APPS)
        if (busy.isEmpty()) Secondary(stringResource(R.string.live_quiet))
        val fastest = busy.firstOrNull()?.second?.let { it.downSpeed + it.upSpeed } ?: 0
        for ((uid, traffic) in busy) {
            val app = apps.find { it.uid == uid }
            Row(
                Modifier.fillMaxWidth(),
                Arrangement.spacedBy(12.dp),
                Alignment.CenterVertically,
            ) {
                AppIcon(app?.packageName.orEmpty(), 44.dp, app?.label, R.drawable.ic_settings)
                Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                    val name = app?.label ?: stringResource(
                        if (uid == EngineState.UNIDENTIFIED) R.string.unidentified else R.string.system,
                    )
                    Text(
                        name,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Secondary(speedsText(traffic.downSpeed, traffic.upSpeed, unit))
                    TrafficBar(traffic.downSpeed, traffic.upSpeed, fastest)
                }
            }
        }
        if (!state.measuresAllApps) Secondary(stringResource(R.string.measured_restricted))
    }
}

@Composable
private fun UsageRow(usage: AppUsage, biggest: Long, apps: List<InstalledApp>) {
    // An app that has been removed since is still known by its package name.
    val app = apps.find { it.packageName == usage.app }
    val name = when (usage.app) {
        UsageStore.UNIDENTIFIED -> stringResource(R.string.unidentified)
        UsageStore.SYSTEM -> stringResource(R.string.system)
        else -> app?.label ?: usage.app
    }
    Panel {
        Row(Modifier.padding(16.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            val isApp = usage.app != UsageStore.UNIDENTIFIED && usage.app != UsageStore.SYSTEM
            AppIcon(usage.app, 48.dp, name.takeIf { isApp }, R.drawable.ic_settings)
            Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        name,
                        Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(Speed.formatBytes(usage.down + usage.up), style = NumberStyle.copy(fontSize = 20.sp))
                }
                TrafficBar(usage.down, usage.up, biggest)
                Secondary(bytesText(usage.down, usage.up))
            }
        }
    }
}

/** Download and upload one after the other, as a part of [full]. */
@Composable
private fun TrafficBar(down: Long, up: Long, full: Long) {
    val colors = LocalTrafficColors.current
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    Canvas(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape)) {
        drawRect(track)
        if (full <= 0) return@Canvas
        val middle = size.width * down / full
        val end = size.width * (down + up) / full
        drawRect(colors.up, size = Size(end, size.height))
        drawRect(colors.down, size = Size(middle, size.height))
    }
}
