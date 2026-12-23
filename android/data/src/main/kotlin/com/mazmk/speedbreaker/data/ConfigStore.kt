package com.mazmk.speedbreaker.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import com.mazmk.speedbreaker.core.AppRule
import com.mazmk.speedbreaker.core.Config
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The saved configuration, shared by the UI and the service.
 *
 * Reading the few rows once at the start is quick, and lets the service decide what to do without
 * waiting. Changes are visible at once and written in the background.
 */
class ConfigStore internal constructor(
    private val dao: ConfigDao,
    private val writer: ExecutorService,
    private val old: SharedPreferences,
) {
    // Only used on the writer thread.
    private val createdAt = mutableMapOf<String, Long>()
    private var settingsCreatedAt = System.currentTimeMillis()

    private val state = MutableStateFlow(writer.submit(Callable { load() }).get())
    val config: StateFlow<Config> = state.asStateFlow()

    @Synchronized
    fun update(change: (Config) -> Config) {
        val before = state.value
        val next = change(before)
        if (next == before) return
        state.value = next
        writer.execute { attempt("save the configuration") { save(before, next) } }
    }

    private fun save(before: Config, next: Config) {
        val now = System.currentTimeMillis()
        dao.replace(
            SettingsRow(
                enabled = next.enabled,
                globalDown = next.globalDown,
                globalUp = next.globalUp,
                includeLocalNetwork = next.includeLocalNetwork,
                unit = next.unit,
                measureAllApps = next.measureAllApps,
                startAfterRestart = next.startAfterRestart,
                theme = next.theme,
                createdAt = settingsCreatedAt,
                modifiedAt = now,
            ),
            next.apps.filter { (name, rule) -> before.apps[name] != rule }.map { (name, rule) ->
                val created = createdAt.getOrPut(name) { now }
                AppRuleRow(name, rule.mode, rule.down, rule.up, created, now)
            },
            before.apps.keys - next.apps.keys,
        )
        createdAt.keys.retainAll(next.apps.keys)
    }

    // An unreadable configuration must not keep the app from starting.
    private fun load(): Config = attempt("load the configuration") { read() ?: moveFromVersion01() }
        ?: Config()

    private fun read(): Config? {
        val row = dao.settings() ?: return null
        settingsCreatedAt = row.createdAt
        val rules = dao.rules()
        rules.forEach { createdAt[it.packageName] = it.createdAt }
        return Config(
            enabled = row.enabled,
            globalDown = row.globalDown,
            globalUp = row.globalUp,
            apps = rules.associate { it.packageName to AppRule(it.mode, it.down, it.up) },
            includeLocalNetwork = row.includeLocalNetwork,
            unit = row.unit,
            measureAllApps = row.measureAllApps,
            startAfterRestart = row.startAfterRestart,
            theme = row.theme,
        )
    }

    /** Version 0.1 kept the configuration as text in the preferences. */
    private fun moveFromVersion01(): Config? {
        val text = old.getString(OLD_KEY, null) ?: return null
        val config = Config.fromJson(text)
        save(Config(), config)
        old.edit { remove(OLD_KEY) }
        return config
    }

    private fun <T> attempt(what: String, action: () -> T): T? = try {
        action()
    } catch (e: Exception) {
        Log.e("SpeedBreaker", "Couldn't $what", e)
        null
    }

    companion object {
        private const val OLD_KEY = "config"

        @Volatile
        private var instance: ConfigStore? = null

        fun get(context: Context): ConfigStore = instance ?: synchronized(this) {
            instance ?: ConfigStore(
                SpeedBreakerDatabase.get(context).config(),
                SpeedBreakerDatabase.writer,
                context.applicationContext.getSharedPreferences("speedbreaker", Context.MODE_PRIVATE),
            ).also { instance = it }
        }
    }
}
