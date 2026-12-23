package com.mazmk.speedbreaker.networking

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class Status { OFF, PERMISSION_REQUIRED, STARTING, ACTIVE, WAITING_FOR_NETWORK, ERROR }

/** Why the limiter stopped by itself. */
enum class Problem { ANOTHER_VPN, TUNNEL_REFUSED, ENGINE_FAILED, ENGINE_STALLED, KEEPS_CRASHING }

data class Traffic(
    val downSpeed: Long = 0,
    val upSpeed: Long = 0,
    val downTotal: Long = 0,
    val upTotal: Long = 0,
    /** Connections and packets refused because the app is blocked. */
    val refused: Long = 0,
)

/** What is really happening, as reported by the running engine and never by the saved settings. */
data class EngineState(
    val status: Status = Status.OFF,
    val problem: Problem? = null,
    /** False if only limited and blocked apps use the tunnel. Then nothing else can be measured. */
    val measuresAllApps: Boolean = true,
    /**
     * "Block connections without VPN" is on in the system settings, as far as we last knew. Android
     * then blocks all internet while the limiter is off.
     */
    val lockdown: Boolean = false,
    val total: Traffic = Traffic(),
    /** By UID. -1 is traffic that couldn't be identified. */
    val apps: Map<Int, Traffic> = emptyMap(),
) {
    val isRunning: Boolean
        get() = status == Status.STARTING || status == Status.ACTIVE ||
            status == Status.WAITING_FOR_NETWORK

    companion object {
        const val UNIDENTIFIED = -1

        internal val mutable = MutableStateFlow(EngineState())
        val current: StateFlow<EngineState> = mutable.asStateFlow()
    }
}
