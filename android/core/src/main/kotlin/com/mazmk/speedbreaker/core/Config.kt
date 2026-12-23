package com.mazmk.speedbreaker.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Limits are whole bytes per second. Unlimited is null, never zero. */
object Limits {
    const val MIN = 8_000L
    const val MAX = 10_000_000_000L

    fun isValid(limit: Long?): Boolean = limit == null || limit in MIN..MAX
}

@Serializable
enum class AppMode { NORMAL, LIMITED, BLOCKED }

/** The limits are kept while the mode is something else, so switching back restores them. */
@Serializable
data class AppRule(
    val mode: AppMode = AppMode.NORMAL,
    val down: Long? = null,
    val up: Long? = null,
) {
    init {
        require(Limits.isValid(down) && Limits.isValid(up)) { "limit out of range" }
    }

    /** False if the app is treated like any other, for example "limited" without any limit. */
    val isRestricting: Boolean
        get() = when (mode) {
            AppMode.NORMAL -> false
            AppMode.LIMITED -> down != null || up != null
            AppMode.BLOCKED -> true
        }
}

@Serializable
enum class SpeedUnit { BYTES, BITS }

@Serializable
enum class Theme { SYSTEM, LIGHT, DARK }

@Serializable
data class Config(
    val version: Int = VERSION,
    /** What the user asked for. Whether it is in force is only known from the engine's state. */
    val enabled: Boolean = false,
    val globalDown: Long? = null,
    val globalUp: Long? = null,
    /** By package name. */
    val apps: Map<String, AppRule> = emptyMap(),
    /** Also send traffic to devices on the local network through the limiter. */
    val includeLocalNetwork: Boolean = false,
    val unit: SpeedUnit = SpeedUnit.BYTES,
    /** Send every app through the limiter even without a limit for all apps, to measure them. */
    val measureAllApps: Boolean = false,
    /** Turn the limiter back on after a restart of the phone, if it was on before. */
    val startAfterRestart: Boolean = true,
    val theme: Theme = Theme.SYSTEM,
) {
    init {
        require(Limits.isValid(globalDown) && Limits.isValid(globalUp)) { "limit out of range" }
    }

    fun toJson(): String = json.encodeToString(serializer(), this)

    companion object {
        const val VERSION = 1
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        /** Throws [IllegalArgumentException] if the text isn't a valid configuration. */
        fun fromJson(text: String): Config {
            val config = json.decodeFromString(serializer(), text)
            require(config.version in 1..VERSION) { "made by a newer version" }
            return config
        }
    }
}
