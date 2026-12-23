package com.mazmk.speedbreaker.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mazmk.speedbreaker.AppViewModel
import com.mazmk.speedbreaker.Connection
import com.mazmk.speedbreaker.Live
import com.mazmk.speedbreaker.NetworkInfo
import com.mazmk.speedbreaker.R
import com.mazmk.speedbreaker.Source
import com.mazmk.speedbreaker.core.AppMode
import com.mazmk.speedbreaker.core.Config
import com.mazmk.speedbreaker.core.Speed
import com.mazmk.speedbreaker.core.SpeedUnit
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
        item { MasterSwitch(state, onToggle) }
        if (!state.isRunning && state.lockdown) {
            item {
                val context = LocalContext.current
                Notice(stringResource(R.string.lockdown_notice), important = true) {
                    TextButton({ context.open(Intent(Settings.ACTION_VPN_SETTINGS)) }) {
                        Text(stringResource(R.string.open_vpn_settings))
                    }
                }
            }
        } else if (!state.isRunning && network.otherVpn) {
            item { Notice(stringResource(R.string.other_vpn_notice), important = false) }
        }
        if (state.isRunning && !config.restrictsAnything()) {
            item { Notice(stringResource(R.string.nothing_restricted), important = false) }
        }
        item { SpeedSection(live, state, config) }
        item {
            Section(stringResource(R.string.limits_for_all)) {
                LimitRow(stringResource(R.string.download_limit), config.globalDown, config.unit) {
                    viewModel.store.update { old -> old.copy(globalDown = it) }
                }
                LimitRow(stringResource(R.string.upload_limit), config.globalUp, config.unit) {
                    viewModel.store.update { old -> old.copy(globalUp = it) }
                }
            }
        }
        item {
            val rules = config.apps.filter {
                it.value.isRestricting && (installed == null || it.key in installed)
            }.values
            val blocked = rules.count { it.mode == AppMode.BLOCKED }
            AppsSection(limited = rules.size - blocked, blocked, state.isRunning, onShowApps)
        }
        item { SessionSection(state) }
        item { NetworkSection(network) }
    }
}

private fun Config.restrictsAnything() =
    globalDown != null || globalUp != null || apps.values.any { it.isRestricting }

@Composable
private fun MasterSwitch(state: EngineState, onToggle: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            when {
                state.status == Status.ERROR -> colors.errorContainer
                state.isRunning -> colors.primaryContainer
                else -> colors.surfaceContainerHigh
            },
        ),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .toggleable(state.isRunning, role = Role.Switch, onValueChange = onToggle)
                .padding(20.dp),
            Arrangement.spacedBy(16.dp),
            Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.limiter), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(statusText(state)))
            }
            Switch(state.isRunning, onCheckedChange = null)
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
private fun SpeedSection(live: Live, state: EngineState, config: Config) {
    val colors = LocalTrafficColors.current
    Section(stringResource(R.string.speed_now)) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            val now = live.latest
            BigSpeed(R.string.download, colors.down, now?.down, config.unit, Modifier.weight(1f))
            BigSpeed(R.string.upload, colors.up, now?.up, config.unit, Modifier.weight(1f))
        }
        if (live.source != Source.NONE) {
            // While the limiter is off, the limits aren't in force and don't belong in the graph.
            val limits = config.takeIf { live.source == Source.LIMITER }
            SpeedGraph(live.samples, limits?.globalDown, limits?.globalUp, config.unit)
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

@Composable
internal fun BigSpeed(
    label: Int,
    color: Color,
    speed: Long?,
    unit: SpeedUnit,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Dot(color)
            Text(stringResource(label), style = MaterialTheme.typography.labelLarge)
        }
        Text(
            speed?.let { Speed.format(it, unit) } ?: "–",
            style = MaterialTheme.typography.headlineMedium,
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = 28.sp),
        )
    }
}

@Composable
private fun AppsSection(limited: Int, blocked: Int, running: Boolean, onShow: () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Row(
            Modifier.clickable(role = Role.Button, onClick = onShow).padding(16.dp),
            Arrangement.spacedBy(8.dp),
            Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                SectionTitle(stringResource(R.string.app_rules))
                Text(
                    pluralStringResource(R.plurals.limited_apps, limited, limited) + ", " +
                        pluralStringResource(R.plurals.blocked_apps, blocked, blocked),
                )
                if (!running && limited + blocked > 0) Secondary(stringResource(R.string.rules_waiting))
            }
            Icon(painterResource(R.drawable.ic_chevron), contentDescription = null)
        }
    }
}

@Composable
private fun SessionSection(state: EngineState) {
    Section(stringResource(R.string.this_session)) {
        if (state.isRunning) {
            Fact(stringResource(R.string.downloaded), Speed.formatBytes(state.total.downTotal))
            Fact(stringResource(R.string.uploaded), Speed.formatBytes(state.total.upTotal))
        } else {
            Secondary(stringResource(R.string.session_off))
        }
    }
}

@Composable
private fun NetworkSection(network: NetworkInfo) {
    Section(stringResource(R.string.network)) {
        val connection = when (network.connection) {
            Connection.WIFI -> R.string.wifi
            Connection.MOBILE -> R.string.mobile_data
            Connection.ETHERNET -> R.string.ethernet
            Connection.OTHER -> R.string.other_connection
            null -> R.string.no_connection
        }
        Fact(stringResource(R.string.connection), stringResource(connection))
        if (network.connection != null) {
            val internet = if (network.hasInternet) R.string.reachable else R.string.not_reachable
            Fact(stringResource(R.string.internet), stringResource(internet))
        }
        network.interfaceName?.let { Fact(stringResource(R.string.network_interface), it) }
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
