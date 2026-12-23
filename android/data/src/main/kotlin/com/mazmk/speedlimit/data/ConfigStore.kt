package com.mazmk.speedlimit.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.mazmk.speedlimit.core.Config
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The saved configuration, shared by the UI and the service.
 *
 * Prototype storage: one JSON document in preferences. Room replaces it when usage history arrives.
 */
class ConfigStore private constructor(private val preferences: SharedPreferences) {
    private val state = MutableStateFlow(load())
    val config: StateFlow<Config> = state.asStateFlow()

    @Synchronized
    fun update(change: (Config) -> Config) {
        val next = change(state.value)
        if (next == state.value) return
        preferences.edit { putString(KEY, next.toJson()) }
        state.value = next
    }

    private fun load(): Config {
        val text = preferences.getString(KEY, null) ?: return Config()
        // An unreadable configuration must not keep the app from starting.
        return runCatching { Config.fromJson(text) }.getOrDefault(Config())
    }

    companion object {
        private const val KEY = "config"

        @Volatile
        private var instance: ConfigStore? = null

        fun get(context: Context): ConfigStore = instance ?: synchronized(this) {
            instance ?: ConfigStore(
                context.applicationContext.getSharedPreferences("speedlimit", Context.MODE_PRIVATE),
            ).also { instance = it }
        }
    }
}
