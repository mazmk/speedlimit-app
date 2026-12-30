package com.mazmk.speedbreaker.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.StatusBarManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon as TileIcon
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mazmk.speedbreaker.AppViewModel
import com.mazmk.speedbreaker.R
import com.mazmk.speedbreaker.core.Config
import com.mazmk.speedbreaker.core.SpeedUnit
import com.mazmk.speedbreaker.core.Theme
import com.mazmk.speedbreaker.networking.EngineState
import com.mazmk.speedbreaker.networking.LimiterTileService
import com.mazmk.speedbreaker.networking.Status
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Question(val title: Int, val text: Int, val confirm: Int) {
    CLEAR(R.string.clear_history, R.string.clear_history_text, R.string.clear),
    RESET(R.string.reset, R.string.reset_text, R.string.reset_button),
}

@Composable
fun SettingsScreen(viewModel: AppViewModel) {
    val config by viewModel.store.config.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val snackbars = remember { SnackbarHostState() }
    var question by rememberSaveable { mutableStateOf<Question?>(null) }
    var showLicences by rememberSaveable { mutableStateOf(false) }
    fun change(edit: (Config) -> Config) = viewModel.store.update(edit)

    val export = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { file ->
        if (file != null) scope.launch {
            val saved = writeConfig(context, file, viewModel.store.config.value)
            snackbars.showSnackbar(
                resources.getString(if (saved) R.string.exported else R.string.export_failed),
            )
        }
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { file ->
        if (file != null) scope.launch {
            val read = readConfig(context, file)
            // Importing must not turn the limiter on or off by itself.
            if (read != null) change { read.copy(enabled = it.enabled) }
            snackbars.showSnackbar(
                resources.getString(if (read != null) R.string.imported else R.string.import_failed),
            )
        }
    }

    Screen(stringResource(R.string.settings), snackbar = { SnackbarHost(snackbars) }) {
        item {
            Section(stringResource(R.string.appearance)) {
                Label(R.drawable.ic_units, R.string.speed_units)
                Choice(
                    listOf(SpeedUnit.BYTES to R.string.bytes, SpeedUnit.BITS to R.string.bits),
                    config.unit,
                ) { unit -> change { it.copy(unit = unit) } }
                Label(R.drawable.ic_theme, R.string.theme)
                Choice(
                    listOf(
                        Theme.SYSTEM to R.string.theme_system,
                        Theme.LIGHT to R.string.theme_light,
                        Theme.DARK to R.string.theme_dark,
                    ),
                    config.theme,
                ) { theme -> change { it.copy(theme = theme) } }
            }
        }
        item {
            Section(stringResource(R.string.limits_for_all)) {
                LimitTiles(
                    config.globalDown, config.globalUp, config.unit,
                    onDown = { change { old -> old.copy(globalDown = it) } },
                    onUp = { change { old -> old.copy(globalUp = it) } },
                )
            }
        }
        item {
            Section(stringResource(R.string.limiter)) {
                SwitchRow(
                    R.drawable.ic_home, R.string.local_network, R.string.local_network_text,
                    config.includeLocalNetwork,
                ) {
                    change { old -> old.copy(includeLocalNetwork = it) }
                }
                SwitchRow(
                    R.drawable.ic_measure, R.string.measure_all, R.string.measure_all_text,
                    config.measureAllApps,
                ) {
                    change { old -> old.copy(measureAllApps = it) }
                }
                SwitchRow(
                    R.drawable.ic_restart, R.string.start_after_restart, R.string.start_after_restart_text,
                    config.startAfterRestart,
                ) { change { old -> old.copy(startAfterRestart = it) } }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    ActionRow(R.drawable.ic_tile, R.string.add_tile, stringResource(R.string.add_tile_text)) {
                        addTile(context)
                    }
                }
            }
        }
        item { SystemSection() }
        item {
            Section(stringResource(R.string.your_data)) {
                Secondary(stringResource(R.string.privacy_text))
                ActionRow(R.drawable.ic_export, R.string.export_settings, stringResource(R.string.export_settings_text)) {
                    export.launchOrExplain(context, "speed-breaker-settings.json")
                }
                ActionRow(R.drawable.ic_import, R.string.import_settings, stringResource(R.string.import_settings_text)) {
                    // Some file managers don't know the type of .json files.
                    import.launchOrExplain(context, arrayOf("*/*"))
                }
                ActionRow(R.drawable.ic_history, R.string.clear_history, null) { question = Question.CLEAR }
                ActionRow(R.drawable.ic_reset, R.string.reset, null) { question = Question.RESET }
            }
        }
        item {
            Section(stringResource(R.string.about)) {
                val version = remember {
                    context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
                }
                SettingRow(R.drawable.ic_version, R.string.version, version)
                ActionRow(R.drawable.ic_licence, R.string.licences, null) { showLicences = true }
            }
        }
    }

    question?.let { asked ->
        AlertDialog(
            onDismissRequest = { question = null },
            title = { Text(stringResource(asked.title)) },
            text = { Text(stringResource(asked.text)) },
            confirmButton = {
                TextButton({
                    when (asked) {
                        Question.CLEAR -> viewModel.usage.clear()
                        Question.RESET -> viewModel.store.update { Config() }
                    }
                    question = null
                }) { Text(stringResource(asked.confirm)) }
            },
            dismissButton = {
                TextButton({ question = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    if (showLicences) Licences { showLicences = false }
}

/** What Android currently allows. Read again on return, because it changes in other apps' screens. */
@SuppressLint("BatteryLife")  // the limiter has to keep running, and this app isn't on Google Play
@Composable
private fun SystemSection() {
    val context = LocalContext.current
    val state by EngineState.current.collectAsStateWithLifecycle()
    var visits by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        visits++
        onPauseOrDispose {}
    }
    val vpnAllowed = remember(visits, state.status) { VpnService.prepare(context) == null }
    val unrestricted = remember(visits) {
        context.getSystemService(PowerManager::class.java)
            .isIgnoringBatteryOptimizations(context.packageName)
    }
    val notifies = remember(visits) {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }
    Section(stringResource(R.string.android_settings)) {
        val vpn = when {
            state.status == Status.ACTIVE -> R.string.vpn_running
            state.isRunning -> R.string.vpn_no_network
            vpnAllowed -> R.string.vpn_allowed
            else -> R.string.vpn_not_allowed
        }
        SettingRow(R.drawable.ic_key, R.string.vpn_status, stringResource(vpn))
        ActionRow(R.drawable.ic_lock, R.string.always_on, stringResource(R.string.always_on_text)) {
            context.open(Intent(Settings.ACTION_VPN_SETTINGS))
        }
        ActionRow(
            R.drawable.ic_battery, R.string.battery,
            stringResource(if (unrestricted) R.string.battery_unrestricted else R.string.battery_text),
        ) {
            val intent = if (unrestricted) {
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            } else {
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.fromParts("package", context.packageName, null),
                )
            }
            context.open(intent)
        }
        ActionRow(
            R.drawable.ic_bell, R.string.notifications,
            stringResource(if (notifies) R.string.notifications_on else R.string.notifications_off),
        ) {
            context.open(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
            )
        }
    }
}

@Composable
private fun Label(icon: Int, title: Int) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Badge(icon)
        Text(stringResource(title))
    }
}

/** An icon, a title with an explanation, and something at the end. */
@Composable
private fun SettingRow(
    icon: Int,
    title: Int,
    text: String?,
    modifier: Modifier = Modifier,
    end: @Composable () -> Unit = {},
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        Badge(icon)
        Column(Modifier.weight(1f)) {
            Text(stringResource(title))
            if (text != null) Secondary(text)
        }
        end()
    }
}

@Composable
private fun SwitchRow(icon: Int, title: Int, text: Int, checked: Boolean, onChange: (Boolean) -> Unit) =
    SettingRow(
        icon, title, stringResource(text),
        Modifier.toggleable(checked, role = Role.Switch, onValueChange = onChange),
    ) { Switch(checked, onCheckedChange = null) }

@Composable
private fun ActionRow(icon: Int, title: Int, text: String?, onClick: () -> Unit) =
    SettingRow(icon, title, text, Modifier.clickable(role = Role.Button, onClick = onClick)) {
        Icon(
            painterResource(R.drawable.ic_chevron),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

@Composable
private fun Licences(onClose: () -> Unit) {
    val resources = LocalResources.current
    val lwip = remember(resources) {
        resources.openRawResource(com.mazmk.speedbreaker.networking.R.raw.speedbreaker_lwip_license)
            .bufferedReader().use { it.readText() }
    }
    val barlow = remember(resources) {
        resources.openRawResource(R.raw.barlow_license).bufferedReader().use { it.readText() }
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.licences)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.licences_text))
                Text(lwip, style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.licences_font))
                Text(barlow, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClose) { Text(stringResource(R.string.close)) } },
    )
}

/** Opens a system screen. A few phones lack some of them. */
internal fun Context.open(intent: Intent) {
    try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        explainMissingScreen()
    }
}

private fun <T> androidx.activity.result.ActivityResultLauncher<T>.launchOrExplain(
    context: Context,
    input: T,
) {
    try {
        launch(input)
    } catch (_: ActivityNotFoundException) {
        context.explainMissingScreen()
    }
}

private fun Context.explainMissingScreen() =
    Toast.makeText(this, R.string.screen_missing, Toast.LENGTH_LONG).show()

@androidx.annotation.RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun addTile(context: Context) {
    context.getSystemService(StatusBarManager::class.java).requestAddTileService(
        ComponentName(context, LimiterTileService::class.java),
        context.getString(R.string.app_name),
        TileIcon.createWithResource(
            context, com.mazmk.speedbreaker.networking.R.drawable.speedbreaker_ic_notification,
        ),
        context.mainExecutor,
    ) { result ->
        if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) {
            Toast.makeText(context, R.string.tile_present, Toast.LENGTH_SHORT).show()
        }
    }
}

private suspend fun writeConfig(context: Context, file: Uri, config: Config): Boolean =
    withContext(Dispatchers.IO) {
        try {
            val stream = context.contentResolver.openOutputStream(file, "wt") ?: return@withContext false
            stream.use { it.write(config.copy(enabled = false).toJson().toByteArray()) }
            true
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

private const val MAX_FILE_BYTES = 1_000_000

/** Null if the file can't be read or isn't a valid configuration. */
private suspend fun readConfig(context: Context, file: Uri): Config? = withContext(Dispatchers.IO) {
    try {
        val stream = context.contentResolver.openInputStream(file) ?: return@withContext null
        val bytes = stream.use { it.readNBytesCompat(MAX_FILE_BYTES + 1) }
        if (bytes.size > MAX_FILE_BYTES) null else Config.fromJson(bytes.decodeToString())
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

// InputStream.readNBytes() needs Android 13.
private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (out.size() < limit) {
        val count = read(buffer, 0, minOf(buffer.size, limit - out.size()))
        if (count < 0) break
        out.write(buffer, 0, count)
    }
    return out.toByteArray()
}
