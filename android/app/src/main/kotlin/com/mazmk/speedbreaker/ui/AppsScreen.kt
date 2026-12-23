package com.mazmk.speedbreaker.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mazmk.speedbreaker.AppViewModel
import com.mazmk.speedbreaker.InstalledApp
import com.mazmk.speedbreaker.R
import com.mazmk.speedbreaker.core.AppMode
import com.mazmk.speedbreaker.core.AppRule
import com.mazmk.speedbreaker.core.Speed
import com.mazmk.speedbreaker.core.SpeedUnit
import com.mazmk.speedbreaker.networking.EngineState
import com.mazmk.speedbreaker.networking.Traffic

internal enum class Sorting(val label: Int) {
    RESTRICTED(R.string.sort_restricted),
    NAME(R.string.sort_name),
    DATA(R.string.sort_data),
}

internal enum class Filter(val label: Int) {
    ALL(R.string.filter_all),
    LIMITED(R.string.mode_limited),
    BLOCKED(R.string.mode_blocked),
}

/** What the list shows. Background parts of Android appear only on request or if they have a rule. */
internal fun selectApps(
    apps: List<InstalledApp>,
    rules: Map<String, AppRule>,
    traffic: Map<Int, Traffic>,
    query: String,
    filter: Filter,
    sorting: Sorting,
    systemApps: Boolean,
): List<InstalledApp> {
    fun mode(app: InstalledApp) = rules[app.packageName]?.takeIf { it.isRestricting }?.mode
    val shown = apps.filter { app ->
        val mode = mode(app)
        app.label.contains(query.trim(), ignoreCase = true) &&
            (systemApps || !app.isBackgroundSystemApp || mode != null) &&
            when (filter) {
                Filter.ALL -> true
                Filter.LIMITED -> mode == AppMode.LIMITED
                Filter.BLOCKED -> mode == AppMode.BLOCKED
            }
    }
    return when (sorting) {
        Sorting.NAME -> shown
        Sorting.RESTRICTED -> shown.sortedByDescending { mode(it) != null }
        Sorting.DATA -> shown.sortedByDescending { app ->
            traffic[app.uid]?.let { it.downTotal + it.upTotal } ?: 0
        }
    }
}

@Composable
fun AppsScreen(viewModel: AppViewModel, onOpen: (String) -> Unit) {
    val config by viewModel.store.config.collectAsStateWithLifecycle()
    val state by EngineState.current.collectAsStateWithLifecycle()
    val apps by viewModel.apps.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(Filter.ALL) }
    var sorting by rememberSaveable { mutableStateOf(Sorting.RESTRICTED) }
    var systemApps by rememberSaveable { mutableStateOf(false) }

    val traffic = if (sorting == Sorting.DATA) state.apps else emptyMap()
    val visible = remember(apps, config.apps, traffic, query, filter, sorting, systemApps) {
        selectApps(apps.orEmpty(), config.apps, traffic, query, filter, sorting, systemApps)
    }

    Screen(
        stringResource(R.string.apps),
        actions = { SortMenu(sorting) { sorting = it } },
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(stringResource(R.string.search)) },
                    leadingIcon = {
                        Icon(painterResource(R.drawable.ic_search), contentDescription = null)
                    },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton({ query = "" }) {
                                Icon(
                                    painterResource(R.drawable.ic_close),
                                    stringResource(R.string.clear_search),
                                )
                            }
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (option in Filter.entries) {
                        FilterChip(
                            filter == option, { filter = option },
                            { Text(stringResource(option.label)) },
                        )
                    }
                    FilterChip(
                        systemApps, { systemApps = !systemApps },
                        { Text(stringResource(R.string.show_system)) },
                    )
                }
            }
        }
        if (apps == null) {
            item {
                Box(Modifier.fillMaxWidth(), Alignment.Center) { CircularProgressIndicator() }
            }
        } else if (visible.isEmpty()) {
            item { Text(stringResource(R.string.no_apps)) }
        }
        items(visible.size, key = { visible[it].packageName }) { index ->
            val app = visible[index]
            AppRow(
                app, config.apps[app.packageName] ?: AppRule(), state.apps[app.uid],
                state.isRunning, config.unit,
            ) { onOpen(app.packageName) }
        }
    }
}

@Composable
private fun SortMenu(sorting: Sorting, onSort: (Sorting) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton({ open = true }) {
            Icon(painterResource(R.drawable.ic_sort), stringResource(R.string.sort))
        }
        DropdownMenu(open, { open = false }) {
            for (option in Sorting.entries) {
                DropdownMenuItem(
                    text = { Text(stringResource(option.label)) },
                    onClick = {
                        onSort(option)
                        open = false
                    },
                    leadingIcon = { RadioButton(option == sorting, onClick = null) },
                )
            }
        }
    }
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
    ListItem(
        supportingContent = {
            Column {
                Text(ruleText(rule, running, unit))
                if (running && traffic != null) {
                    if (rule.mode == AppMode.BLOCKED && traffic.refused > 0) {
                        val count = traffic.refused.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                        Text(pluralStringResource(R.plurals.refused, count, count))
                    } else {
                        Text(speedsText(traffic.downSpeed, traffic.upSpeed, unit))
                    }
                }
            }
        },
        leadingContent = { AppIcon(app.packageName) },
        trailingContent = if (rule.isRestricting && rule.mode == AppMode.BLOCKED) {
            {
                Icon(
                    painterResource(R.drawable.ic_blocked),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        } else {
            null
        },
        modifier = Modifier.clickable(onClick = onClick),
    ) { Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
}

/** Never says that a rule is in force while the limiter is off. */
@Composable
internal fun ruleText(rule: AppRule, running: Boolean, unit: SpeedUnit): String {
    val text = when {
        !rule.isRestricting -> return stringResource(R.string.mode_normal)
        rule.mode == AppMode.BLOCKED -> stringResource(R.string.mode_blocked)
        else -> stringResource(R.string.mode_limited) + "  " + listOfNotNull(
            rule.down?.let { downText(Speed.format(it, unit)) },
            rule.up?.let { upText(Speed.format(it, unit)) },
        ).joinToString("  ")
    }
    return if (running) text else stringResource(R.string.mode_not_enforced, text)
}
