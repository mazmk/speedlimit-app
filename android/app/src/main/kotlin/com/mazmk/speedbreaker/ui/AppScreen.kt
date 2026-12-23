package com.mazmk.speedbreaker.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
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
import com.mazmk.speedbreaker.networking.EngineState
import com.mazmk.speedbreaker.networking.Traffic

private val MODES = listOf(
    AppMode.NORMAL to R.string.mode_normal,
    AppMode.LIMITED to R.string.mode_limited,
    AppMode.BLOCKED to R.string.mode_blocked,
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
        item { Header(app, ruleText(rule, state.isRunning, config.unit)) }
        item { RuleSection(rule, config, app, ::change) }
        item {
            val live by remember(app.uid) { viewModel.liveSpeeds(app.uid) }
                .collectAsStateWithLifecycle(Live())
            LiveSection(live, state.apps[app.uid], state, rule, config)
        }
    }
}

@Composable
private fun Header(app: InstalledApp, status: String) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(app.packageName, 56.dp)
        Column(Modifier.weight(1f)) {
            Text(status, style = MaterialTheme.typography.titleMedium)
            Secondary(app.packageName)
        }
    }
}

@Composable
private fun RuleSection(
    rule: AppRule,
    config: Config,
    app: InstalledApp,
    onChange: (AppRule) -> Unit,
) {
    Section(stringResource(R.string.internet_access)) {
        Choice(MODES, rule.mode) { onChange(rule.copy(mode = it)) }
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
                LimitRow(
                    stringResource(R.string.download_limit), rule.down, config.unit,
                    note(rule.down, config.globalDown),
                ) { onChange(rule.copy(down = it)) }
                LimitRow(
                    stringResource(R.string.upload_limit), rule.up, config.unit,
                    note(rule.up, config.globalUp),
                ) { onChange(rule.copy(up = it)) }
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
        val colors = LocalTrafficColors.current
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            val now = live.latest
            BigSpeed(R.string.download, colors.down, now?.down, config.unit, Modifier.weight(1f))
            BigSpeed(R.string.upload, colors.up, now?.up, config.unit, Modifier.weight(1f))
        }
        val own = rule.takeIf { it.mode == AppMode.LIMITED }
        SpeedGraph(
            live.samples,
            listOfNotNull(own?.down, config.globalDown).minOrNull(),
            listOfNotNull(own?.up, config.globalUp).minOrNull(),
            config.unit,
        )
        Fact(
            stringResource(R.string.this_session),
            bytesText(traffic?.downTotal ?: 0, traffic?.upTotal ?: 0),
        )
        if (rule.mode == AppMode.BLOCKED) {
            Fact(stringResource(R.string.refused_attempts), (traffic?.refused ?: 0).toString())
        }
    }
}
