package com.mazmk.speedlimit

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mazmk.speedlimit.core.AppMode
import com.mazmk.speedlimit.core.AppRule
import com.mazmk.speedlimit.core.Limits
import com.mazmk.speedlimit.core.Speed
import com.mazmk.speedlimit.core.SpeedUnit
import com.mazmk.speedlimit.data.ConfigStore
import com.mazmk.speedlimit.networking.EngineState
import com.mazmk.speedlimit.networking.Problem
import com.mazmk.speedlimit.networking.Status
import com.mazmk.speedlimit.networking.Traffic

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    store: ConfigStore,
    needsConsent: () -> Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    val config by store.config.collectAsStateWithLifecycle()
    val state by EngineState.current.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val apps by produceState<List<InstalledApp>?>(null) { value = loadInstalledApps(context) }
    var explaining by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var editingPackage by rememberSaveable { mutableStateOf<String?>(null) }

    val visible = remember(apps, query, config.apps) {
        apps.orEmpty()
            .filter { it.label.contains(query.trim(), ignoreCase = true) }
            .sortedByDescending { config.apps[it.packageName]?.isRestricting == true }
    }

    Scaffold(topBar = { TopAppBar(title = { Text(stringResource(R.string.app_name)) }) }) { insets ->
        val direction = LocalLayoutDirection.current
        LazyColumn(
            contentPadding = PaddingValues(
                start = insets.calculateStartPadding(direction) + 16.dp,
                end = insets.calculateEndPadding(direction) + 16.dp,
                top = insets.calculateTopPadding(),
                bottom = insets.calculateBottomPadding() + 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                StatusCard(state) { on ->
                    if (!on) onStop() else if (needsConsent()) explaining = true else onStart()
                }
            }
            item {
                SpeedCard(
                    stringResource(R.string.download), state.isRunning,
                    state.total.downSpeed, state.total.downTotal,
                    config.globalDown, config.unit,
                ) { limit -> store.update { it.copy(globalDown = limit) } }
            }
            item {
                SpeedCard(
                    stringResource(R.string.upload), state.isRunning,
                    state.total.upSpeed, state.total.upTotal,
                    config.globalUp, config.unit,
                ) { limit -> store.update { it.copy(globalUp = limit) } }
            }
            item {
                SettingRow(
                    stringResource(R.string.local_network),
                    stringResource(R.string.local_network_text),
                    config.includeLocalNetwork,
                ) { on -> store.update { it.copy(includeLocalNetwork = on) } }
            }
            item {
                SettingRow(
                    stringResource(R.string.show_bits), null, config.unit == SpeedUnit.BITS,
                ) { on ->
                    store.update { it.copy(unit = if (on) SpeedUnit.BITS else SpeedUnit.BYTES) }
                }
            }
            item {
                Text(stringResource(R.string.apps), style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text(stringResource(R.string.search)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
            if (apps != null && visible.isEmpty()) {
                item { Text(stringResource(R.string.no_apps)) }
            }
            items(visible, key = { it.packageName }) { app ->
                AppRow(
                    app, config.apps[app.packageName] ?: AppRule(), state.apps[app.uid],
                    state.isRunning, config.unit,
                ) { editingPackage = app.packageName }
            }
            state.apps[EngineState.UNIDENTIFIED]?.let { traffic ->
                item {
                    ListItem(supportingContent = { Text(speeds(traffic, config.unit)) }) {
                        Text(stringResource(R.string.unidentified))
                    }
                }
            }
        }
    }

    if (explaining) {
        AlertDialog(
            onDismissRequest = { explaining = false },
            title = { Text(stringResource(R.string.consent_title)) },
            text = { Text(stringResource(R.string.consent_text)) },
            confirmButton = {
                TextButton({
                    explaining = false
                    onStart()
                }) { Text(stringResource(R.string.continue_button)) }
            },
            dismissButton = {
                TextButton({ explaining = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    apps?.find { it.packageName == editingPackage }?.let { app ->
        RuleDialog(
            app, config.apps[app.packageName] ?: AppRule(), config.unit, config.includeLocalNetwork,
            onDismiss = { editingPackage = null },
        ) { rule ->
            store.update { it.copy(apps = it.apps + (app.packageName to rule)) }
            editingPackage = null
        }
    }
}

@Composable
private fun StatusCard(state: EngineState, onToggle: (Boolean) -> Unit) {
    val failed = state.status == Status.ERROR
    val colors = MaterialTheme.colorScheme
    Card(
        colors = CardDefaults.cardColors(
            containerColor = when {
                failed -> colors.errorContainer
                state.isRunning -> colors.primaryContainer
                else -> colors.surfaceContainerHigh
            },
        ),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .toggleable(state.isRunning, role = Role.Switch, onValueChange = onToggle)
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.limiter), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(statusText(state)))
                if (state.isRunning && !state.measuresAllApps) {
                    Text(stringResource(R.string.only_restricted_apps))
                }
            }
            Switch(state.isRunning, onCheckedChange = null)
        }
    }
}

private fun statusText(state: EngineState): Int = when (state.status) {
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
private fun SpeedCard(
    title: String,
    measuring: Boolean,
    speed: Long,
    total: Long,
    limit: Long?,
    unit: SpeedUnit,
    onLimit: (Long?) -> Unit,
) {
    Card {
        Column(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (measuring) {
                Text(Speed.format(speed, unit), style = MaterialTheme.typography.headlineMedium)
                Text(
                    stringResource(R.string.session_total, Speed.formatBytes(total)),
                    style = MaterialTheme.typography.bodySmall,
                )
            } else {
                Text(stringResource(R.string.not_measuring))
            }
            LimitPicker(limit, unit, onLimit)
        }
    }
}

/** Presets, plus a field for any other value. Reports only valid limits. */
@Composable
private fun LimitPicker(limit: Long?, unit: SpeedUnit, onLimit: (Long?) -> Unit) {
    var custom by remember(unit) { mutableStateOf("") }
    val parsed = Speed.parseKilo(custom, unit)
    Text(
        stringResource(
            R.string.current_limit,
            limit?.let { Speed.format(it, unit) } ?: stringResource(R.string.unlimited),
        ),
    )
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(limit == null, { onLimit(null) }, { Text(stringResource(R.string.unlimited)) })
        for (preset in Speed.PRESETS) {
            FilterChip(limit == preset, { onLimit(preset) }, { Text(Speed.format(preset, unit)) })
        }
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = custom,
            onValueChange = { custom = it },
            label = {
                val bits = unit == SpeedUnit.BITS
                Text(stringResource(if (bits) R.string.custom_kbit else R.string.custom_kb))
            },
            isError = custom.isNotBlank() && parsed == null,
            supportingText = if (custom.isBlank() || parsed != null) null else {
                {
                    Text(
                        stringResource(
                            R.string.custom_error,
                            Speed.format(Limits.MIN, unit), Speed.format(Limits.MAX, unit),
                        ),
                    )
                }
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.weight(1f).widthIn(max = 280.dp),
        )
        TextButton(
            onClick = {
                onLimit(parsed)
                custom = ""
            },
            enabled = parsed != null,
        ) { Text(stringResource(R.string.save)) }
    }
}

@Composable
private fun SettingRow(
    title: String,
    text: String?,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    ListItem(
        supportingContent = text?.let { { Text(it) } },
        trailingContent = { Switch(checked, onCheckedChange = null) },
        modifier = Modifier.toggleable(checked, role = Role.Switch, onValueChange = onChange),
    ) { Text(title) }
}

@Composable
private fun AppRow(
    app: InstalledApp,
    rule: AppRule,
    traffic: Traffic?,
    running: Boolean,
    unit: SpeedUnit,
    onClick: () -> Unit,
) {
    val mode = when {
        !rule.isRestricting -> stringResource(R.string.mode_normal)
        rule.mode == AppMode.BLOCKED -> stringResource(R.string.mode_blocked)
        else -> stringResource(R.string.mode_limited) + " " + listOfNotNull(
            rule.down?.let { "↓ " + Speed.format(it, unit) },
            rule.up?.let { "↑ " + Speed.format(it, unit) },
        ).joinToString(" ")
    }
    ListItem(
        supportingContent = {
            Column {
                Text(
                    if (rule.isRestricting && !running) {
                        stringResource(R.string.mode_not_enforced, mode)
                    } else {
                        mode
                    },
                )
                if (running && traffic != null) {
                    if (rule.mode == AppMode.BLOCKED && traffic.refused > 0) {
                        Text(stringResource(R.string.refused, traffic.refused))
                    } else {
                        Text(speeds(traffic, unit))
                    }
                }
            }
        },
        leadingContent = {
            val icon = remember(app) { app.icon.toBitmap(96, 96).asImageBitmap() }
            Image(icon, contentDescription = null, Modifier.size(40.dp))
        },
        modifier = Modifier.clickable(onClick = onClick),
    ) { Text(app.label) }
}

private fun speeds(traffic: Traffic, unit: SpeedUnit) =
    "↓ ${Speed.format(traffic.downSpeed, unit)}  ↑ ${Speed.format(traffic.upSpeed, unit)}"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RuleDialog(
    app: InstalledApp,
    saved: AppRule,
    unit: SpeedUnit,
    includeLocalNetwork: Boolean,
    onDismiss: () -> Unit,
    onSave: (AppRule) -> Unit,
) {
    var rule by remember(app) { mutableStateOf(saved) }
    val modes = listOf(
        AppMode.NORMAL to R.string.mode_normal,
        AppMode.LIMITED to R.string.mode_limited,
        AppMode.BLOCKED to R.string.mode_blocked,
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(app.label) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    modes.forEachIndexed { index, (mode, label) ->
                        SegmentedButton(
                            selected = rule.mode == mode,
                            onClick = { rule = rule.copy(mode = mode) },
                            shape = SegmentedButtonDefaults.itemShape(index, modes.size),
                        ) { Text(stringResource(label)) }
                    }
                }
                when (rule.mode) {
                    AppMode.NORMAL -> Text(stringResource(R.string.rule_normal))
                    AppMode.LIMITED -> {
                        Text(stringResource(R.string.rule_limited))
                        val heading = MaterialTheme.typography.titleSmall
                        Text(stringResource(R.string.download), style = heading)
                        LimitPicker(rule.down, unit) { rule = rule.copy(down = it) }
                        Text(stringResource(R.string.upload), style = heading)
                        LimitPicker(rule.up, unit) { rule = rule.copy(up = it) }
                    }
                    AppMode.BLOCKED -> {
                        Text(stringResource(R.string.rule_blocked))
                        if (!includeLocalNetwork) Text(stringResource(R.string.rule_blocked_local))
                    }
                }
                if (rule.mode != AppMode.NORMAL && app.sharesUidWith.isNotEmpty()) {
                    Text(stringResource(R.string.rule_shared, app.sharesUidWith.joinToString()))
                }
            }
        },
        confirmButton = {
            TextButton({ onSave(rule) }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
