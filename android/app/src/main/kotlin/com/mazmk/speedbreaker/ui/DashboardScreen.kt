package com.mazmk.speedbreaker.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mazmk.speedbreaker.AppViewModel
import com.mazmk.speedbreaker.Connection
import com.mazmk.speedbreaker.InstalledApp
import com.mazmk.speedbreaker.Live
import com.mazmk.speedbreaker.NetworkInfo
import com.mazmk.speedbreaker.R
import com.mazmk.speedbreaker.Source
import com.mazmk.speedbreaker.core.AppMode
import com.mazmk.speedbreaker.core.AppRule
import com.mazmk.speedbreaker.core.Config
import com.mazmk.speedbreaker.core.Speed
import com.mazmk.speedbreaker.networking.EngineState
import com.mazmk.speedbreaker.networking.Problem
import com.mazmk.speedbreaker.networking.Status

@Composable
fun DashboardScreen(viewModel: AppViewModel, onToggle: (Boolean) -> Unit, onShowApps: () -> Unit) {
    val config by viewModel.store.config.collectAsStateWithLifecycle()
    val state by EngineState.current.collectAsStateWithLifecycle()
    val live by viewModel.live.collectAsStateWithLifecycle()
    val network by viewModel.network.collectAsStateWithLifecycle()
    val apps by viewModel.apps.collectAsStateWithLifecycle()
    val installed = apps?.mapTo(mutableSetOf()) { it.packageName }

    Screen(stringResource(R.string.app_name)) {
        item { Hero(live, state, config, onToggle) }
        if (!state.isRunning && state.lockdown) {
            item {
                val context = LocalContext.current
                Notice(stringResource(R.string.lockdown_notice), important = true) {
                    TextButton(
                        { context.open(Intent(Settings.ACTION_VPN_SETTINGS)) },
                        contentPadding = PaddingValues(0.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = LocalContentColor.current),
                    ) { Text(stringResource(R.string.open_vpn_settings)) }
                }
            }
        } else if (!state.isRunning && network.otherVpn) {
            item { Notice(stringResource(R.string.other_vpn_notice), important = false) }
        }
        if (state.isRunning && !config.restrictsAnything()) {
            item { Notice(stringResource(R.string.nothing_restricted), important = false) }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionTitle(stringResource(R.string.limits_for_all), Modifier.padding(4.dp, 8.dp, 4.dp, 0.dp))
                LimitTiles(
                    config.globalDown, config.globalUp, config.unit,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    onDown = { viewModel.store.update { old -> old.copy(globalDown = it) } },
                    onUp = { viewModel.store.update { old -> old.copy(globalUp = it) } },
                )
            }
        }
        item { GraphSection(live, state, config) }
        item {
            val rules = config.apps.filter {
                it.value.isRestricting && (installed == null || it.key in installed)
            }
            AppsSection(rules, apps.orEmpty(), state.isRunning, onShowApps)
        }
        item { SessionSection(state) }
        item { NetworkSection(network) }
    }
}

private fun Config.restrictsAnything() =
    globalDown != null || globalUp != null || apps.values.any { it.isRestricting }

/** The speeds right now and the switch for everything. */
@Composable
private fun Hero(live: Live, state: EngineState, config: Config, onToggle: (Boolean) -> Unit) {
    Surface(
        Modifier.fillMaxWidth(),
        MaterialTheme.shapes.extraLarge,
        color = Road.Asphalt,
        contentColor = Road.OnAsphalt,
    ) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(16.dp)) {
            // While the limiter is off, the limits aren't in force and don't belong in the gauge.
            val limits = config.takeIf { live.source == Source.LIMITER }
            SpeedGauge(
                live, limits?.globalDown, limits?.globalUp, config.unit, Modifier.padding(top = 4.dp),
            )
            RoadStripes(state.isRunning)
            MasterSwitch(state, onToggle)
        }
    }
}

@Composable
private fun MasterSwitch(state: EngineState, onToggle: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val failed = state.status == Status.ERROR
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (failed) colors.errorContainer else Road.AsphaltRaised,
        contentColor = if (failed) colors.onErrorContainer else Road.OnAsphalt,
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .toggleable(state.isRunning, role = Role.Switch, onValueChange = onToggle)
                .padding(16.dp),
            Arrangement.spacedBy(16.dp),
            Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.limiter), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(statusText(state)), style = MaterialTheme.typography.bodyMedium)
            }
            Switch(
                state.isRunning,
                onCheckedChange = null,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Road.Asphalt,
                    checkedTrackColor = Road.Paint,
                    uncheckedThumbColor = Road.OnAsphaltMuted,
                    uncheckedTrackColor = Road.Asphalt,
                    uncheckedBorderColor = Road.OnAsphaltMuted,
                ),
            )
        }
    }
}

internal fun statusText(state: EngineState): Int = when (state.status) {
    Status.OFF -> R.string.status_off
    Status.PERMISSION_REQUIRED -> R.string.status_permission
    Status.STARTING -> R.string.status_starting
    Status.ACTIVE -> R.string.status_active
    Status.WAITING_FOR_NETWORK -> R.string.status_waiting
    Status.ERROR -> when (state.problem) {
        Problem.ANOTHER_VPN -> R.string.problem_another_vpn
        Problem.TUNNEL_REFUSED -> R.string.problem_tunnel
        Problem.ENGINE_STALLED -> R.string.problem_stalled
        Problem.KEEPS_CRASHING -> R.string.problem_crashing
        Problem.ENGINE_FAILED, null -> R.string.problem_engine
    }
}

@Composable
private fun GraphSection(live: Live, state: EngineState, config: Config) {
    Section(stringResource(R.string.last_minute)) {
        if (live.source != Source.NONE) {
            // While the limiter is off, the limits aren't in force and don't belong in the graph.
            val limits = config.takeIf { live.source == Source.LIMITER }
            SpeedGraph(live.samples, limits?.globalDown, limits?.globalUp, config.unit)
            TrafficLegend()
        }
        Secondary(
            stringResource(
                when {
                    live.source == Source.NONE -> R.string.measured_nothing
                    live.source == Source.PHONE -> R.string.measured_phone
                    !state.measuresAllApps -> R.string.measured_restricted
                    config.includeLocalNetwork -> R.string.measured_all
                    else -> R.string.measured_all_internet
                },
            ),
        )
    }
}

private const val MAX_ICONS = 5

@Composable
private fun AppsSection(
    rules: Map<String, AppRule>,
    apps: List<InstalledApp>,
    running: Boolean,
    onShow: () -> Unit,
) {
    val blocked = rules.values.count { it.mode == AppMode.BLOCKED }
    val limited = rules.size - blocked
    Panel {
        Column(
            Modifier.clickable(role = Role.Button, onClick = onShow).padding(20.dp),
            Arrangement.spacedBy(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle(stringResource(R.string.app_rules), Modifier.weight(1f))
                Icon(painterResource(R.drawable.ic_chevron), contentDescription = null)
            }
            if (rules.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (name in rules.keys.take(MAX_ICONS)) {
                        AppIcon(name, 44.dp, apps.find { it.packageName == name }?.label)
                    }
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val colors = MaterialTheme.colorScheme
                val limitedText = pluralStringResource(R.plurals.limited_apps, limited, limited)
                val blockedText = pluralStringResource(R.plurals.blocked_apps, blocked, blocked)
                if (running && limited > 0) {
                    Pill(limitedText, R.drawable.ic_dashboard, Road.Paint, Road.Asphalt)
                } else {
                    Pill(limitedText, R.drawable.ic_dashboard)
                }
                if (running && blocked > 0) {
                    Pill(blockedText, R.drawable.ic_blocked, colors.errorContainer, colors.onErrorContainer)
                } else {
                    Pill(blockedText, R.drawable.ic_blocked)
                }
            }
            if (!running && rules.isNotEmpty()) Secondary(stringResource(R.string.rules_waiting))
        }
    }
}

@Composable
private fun SessionSection(state: EngineState) {
    Section(stringResource(R.string.this_session)) {
        if (state.isRunning) {
            SideBySide(
                { Amount(stringResource(R.string.downloaded), Speed.formatBytes(state.total.downTotal), true, it) },
                { Amount(stringResource(R.string.uploaded), Speed.formatBytes(state.total.upTotal), false, it) },
            )
        } else {
            Secondary(stringResource(R.string.session_off))
        }
    }
}

@Composable
private fun NetworkSection(network: NetworkInfo) {
    Section(stringResource(R.string.network)) {
        val (name, icon) = when (network.connection) {
            Connection.WIFI -> R.string.wifi to R.drawable.ic_wifi
            Connection.MOBILE -> R.string.mobile_data to R.drawable.ic_mobile
            Connection.ETHERNET -> R.string.ethernet to R.drawable.ic_ethernet
            Connection.OTHER -> R.string.other_connection to R.drawable.ic_globe
            null -> R.string.no_connection to R.drawable.ic_offline
        }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Badge(icon, 48.dp)
            Column(Modifier.weight(1f)) {
                Text(stringResource(name), style = MaterialTheme.typography.titleMedium)
                if (network.connection != null) {
                    Secondary(
                        stringResource(
                            if (network.hasInternet) R.string.internet_reachable else R.string.internet_not_reachable,
                        ),
                    )
                }
            }
            network.interfaceName?.let { Pill(it) }
        }
    }
}

@Composable
internal fun Fact(name: String, value: String) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 24.dp),
        Arrangement.spacedBy(16.dp),
        Alignment.CenterVertically,
    ) {
        Text(name, Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.titleSmall)
    }
}
