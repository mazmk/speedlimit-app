package com.mazmk.speedbreaker.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mazmk.speedbreaker.AppViewModel
import com.mazmk.speedbreaker.InstalledApp
import com.mazmk.speedbreaker.Live
import com.mazmk.speedbreaker.R
import com.mazmk.speedbreaker.Source
import com.mazmk.speedbreaker.core.AppMode
import com.mazmk.speedbreaker.core.AppRule
import com.mazmk.speedbreaker.core.Config
import com.mazmk.speedbreaker.core.Speed
import com.mazmk.speedbreaker.core.SpeedUnit
import com.mazmk.speedbreaker.networking.EngineState
import com.mazmk.speedbreaker.networking.Traffic

private class Mode(val value: AppMode, val label: Int, val icon: Int)

private val MODES = listOf(
    Mode(AppMode.NORMAL, R.string.mode_normal, R.drawable.ic_normal),
    Mode(AppMode.LIMITED, R.string.mode_limited, R.drawable.ic_dashboard),
    Mode(AppMode.BLOCKED, R.string.mode_blocked, R.drawable.ic_blocked),
)

/** The rule for one app. Changes apply right away. */
@Composable
fun AppScreen(viewModel: AppViewModel, packageName: String, onBack: () -> Unit) {
    val config by viewModel.store.config.collectAsStateWithLifecycle()
    val state by EngineState.current.collectAsStateWithLifecycle()
    val apps by viewModel.apps.collectAsStateWithLifecycle()
    val app = apps?.find { it.packageName == packageName }
    val rule = config.apps[packageName] ?: AppRule()

    fun change(next: AppRule) =
        viewModel.store.update { it.copy(apps = it.apps + (packageName to next)) }

    val context = LocalContext.current
    val systemInfo = @Composable {
        IconButton({
            val details = Settings.ACTION_APPLICATION_DETAILS_SETTINGS
            context.open(Intent(details, Uri.fromParts("package", packageName, null)))
        }) { Icon(painterResource(R.drawable.ic_info), stringResource(R.string.app_info)) }
    }
    Screen(app?.label ?: packageName, onBack, actions = { if (app != null) systemInfo() }) {
        if (app == null) {
            if (apps != null) item { Text(stringResource(R.string.app_missing)) }
            return@Screen
        }
        item { Header(app, rule, state.isRunning, config.unit) }
        item { RuleSection(rule, config, app, ::change) }
        item {
            val live by remember(app.uid) { viewModel.liveSpeeds(app.uid) }
                .collectAsStateWithLifecycle(Live())
            LiveSection(live, state.apps[app.uid], state, rule, config)
        }
    }
}

@Composable
private fun Header(app: InstalledApp, rule: AppRule, running: Boolean, unit: SpeedUnit) {
    Row(
        Modifier.padding(4.dp, 8.dp),
        Arrangement.spacedBy(16.dp),
        Alignment.CenterVertically,
    ) {
        AppIcon(app.packageName, 72.dp, app.label)
        Column(Modifier.weight(1f), Arrangement.spacedBy(8.dp)) {
            Secondary(app.packageName)
            RuleLabel(rule, running, unit)
        }
    }
}

/** The three modes as tiles, in the colours that the rule has everywhere else. */
@Composable
private fun ModeTiles(selected: AppMode, onSelect: (AppMode) -> Unit) {
    if (hasLargeText()) {
        Column(Modifier.selectableGroup(), Arrangement.spacedBy(8.dp)) {
            for (mode in MODES) {
                val isSelected = mode.value == selected
                Row(
                    Modifier.fillMaxWidth().modeTile(mode, isSelected, onSelect).padding(16.dp, 12.dp),
                    Arrangement.spacedBy(12.dp),
                    Alignment.CenterVertically,
                ) { ModeContent(mode, isSelected) }
            }
        }
    } else {
        Row(Modifier.selectableGroup(), Arrangement.spacedBy(8.dp)) {
            for (mode in MODES) {
                val isSelected = mode.value == selected
                Column(
                    Modifier.weight(1f).modeTile(mode, isSelected, onSelect).padding(8.dp, 16.dp),
                    Arrangement.spacedBy(8.dp),
                    Alignment.CenterHorizontally,
                ) { ModeContent(mode, isSelected) }
            }
        }
    }
}

@Composable
private fun Modifier.modeTile(mode: Mode, selected: Boolean, onSelect: (AppMode) -> Unit): Modifier {
    val colors = MaterialTheme.colorScheme
    val color by animateColorAsState(
        when {
            !selected -> colors.surfaceContainerHigh
            mode.value == AppMode.BLOCKED -> colors.error
            mode.value == AppMode.LIMITED -> Road.Paint
            else -> colors.inverseSurface
        },
    )
    return clip(MaterialTheme.shapes.medium)
        .background(color)
        .selectable(selected, role = Role.RadioButton) { onSelect(mode.value) }
}

@Composable
private fun ModeContent(mode: Mode, selected: Boolean) {
    val colors = MaterialTheme.colorScheme
    val color = when {
        !selected -> colors.onSurfaceVariant
        mode.value == AppMode.BLOCKED -> colors.onError
        mode.value == AppMode.LIMITED -> Road.Asphalt
        else -> colors.inverseOnSurface
    }
    Icon(painterResource(mode.icon), contentDescription = null, Modifier.size(28.dp), color)
    Text(stringResource(mode.label), color = color, style = MaterialTheme.typography.labelLarge)
}

@Composable
private fun RuleSection(
    rule: AppRule,
    config: Config,
    app: InstalledApp,
    onChange: (AppRule) -> Unit,
) {
    Section(stringResource(R.string.internet_access)) {
        ModeTiles(rule.mode) { onChange(rule.copy(mode = it)) }
        when (rule.mode) {
            AppMode.NORMAL -> Secondary(stringResource(R.string.rule_normal))
            AppMode.LIMITED -> {
                @Composable
                fun note(own: Long?, all: Long?) =
                    if (all != null && (own == null || own > all)) {
                        stringResource(R.string.lower_limit_applies, Speed.format(all, config.unit))
                    } else {
                        null
                    }
                LimitTiles(
                    rule.down, rule.up, config.unit,
                    onDown = { onChange(rule.copy(down = it)) },
                    onUp = { onChange(rule.copy(up = it)) },
                    downNote = note(rule.down, config.globalDown),
                    upNote = note(rule.up, config.globalUp),
                )
                Secondary(
                    stringResource(
                        if (rule.isRestricting) R.string.rule_limited else R.string.rule_limited_empty,
                    ),
                )
            }
            AppMode.BLOCKED -> {
                Secondary(stringResource(R.string.rule_blocked))
                if (!config.includeLocalNetwork) {
                    Secondary(stringResource(R.string.rule_blocked_local))
                }
            }
        }
        if (rule.mode != AppMode.NORMAL && app.sharesUidWith.isNotEmpty()) {
            val names = app.sharesUidWith.take(MAX_NAMES).joinToString()
            val more = app.sharesUidWith.size - MAX_NAMES
            Secondary(
                if (more > 0) {
                    stringResource(R.string.rule_shared_more, names, more)
                } else {
                    stringResource(R.string.rule_shared, names)
                },
            )
        }
    }
}

private const val MAX_NAMES = 5

@Composable
private fun LiveSection(
    live: Live,
    traffic: Traffic?,
    state: EngineState,
    rule: AppRule,
    config: Config,
) {
    Section(stringResource(R.string.speed_now)) {
        if (live.source != Source.LIMITER) {
            Secondary(stringResource(R.string.app_measured_when_on))
            return@Section
        }
        if (!state.measuresAllApps && !rule.isRestricting) {
            Secondary(stringResource(R.string.app_not_measured))
            return@Section
        }
        val now = live.latest
        SideBySide(
            { Amount(stringResource(R.string.download), speedText(now?.down, config.unit), true, it) },
            { Amount(stringResource(R.string.upload), speedText(now?.up, config.unit), false, it) },
        )
        val own = rule.takeIf { it.mode == AppMode.LIMITED }
        SpeedGraph(
            live.samples,
            listOfNotNull(own?.down, config.globalDown).minOrNull(),
            listOfNotNull(own?.up, config.globalUp).minOrNull(),
            config.unit,
        )
        SectionTitle(stringResource(R.string.this_session))
        SideBySide(
            {
                val amount = Speed.formatBytes(traffic?.downTotal ?: 0)
                Amount(stringResource(R.string.downloaded), amount, true, it)
            },
            {
                val amount = Speed.formatBytes(traffic?.upTotal ?: 0)
                Amount(stringResource(R.string.uploaded), amount, false, it)
            },
        )
        if (rule.mode == AppMode.BLOCKED) {
            Fact(stringResource(R.string.refused_attempts), (traffic?.refused ?: 0).toString())
        }
    }
}

private fun speedText(speed: Long?, unit: SpeedUnit) = speed?.let { Speed.format(it, unit) } ?: "–"
