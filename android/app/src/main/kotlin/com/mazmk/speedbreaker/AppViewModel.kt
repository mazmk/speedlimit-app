package com.mazmk.speedbreaker

import android.app.Application
import android.net.TrafficStats
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mazmk.speedbreaker.data.ConfigStore
import com.mazmk.speedbreaker.data.UsageStore
import com.mazmk.speedbreaker.networking.EngineState
import com.mazmk.speedbreaker.networking.Traffic
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class Sample(val atMillis: Long, val down: Long, val up: Long)

/** Where measured speeds come from. */
enum class Source {
    /** The limiter's own count of the traffic that passes through it. */
    LIMITER,

    /** Android's counters for the whole phone, while the limiter is off. */
    PHONE,

    /** Nothing can be measured right now. */
    NONE,
}

data class Live(val source: Source = Source.NONE, val samples: List<Sample> = emptyList()) {
    val latest: Sample? get() = samples.lastOrNull()
}

class AppViewModel(application: Application) : AndroidViewModel(application) {
    val store = ConfigStore.get(application)
    val usage = UsageStore.get(application)

    private val installed = MutableStateFlow<List<InstalledApp>?>(null)

    /** Null until the list has been read. */
    val apps: StateFlow<List<InstalledApp>?> = installed.asStateFlow()
    private var loading: Job? = null

    val network: StateFlow<NetworkInfo> = networkInfo(application)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(2_000), NetworkInfo())

    /** Speeds of all measured traffic over the last minute. */
    val live: StateFlow<Live> = liveSpeeds(uid = null)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(2_000), Live())

    fun refreshApps() {
        if (loading?.isActive == true) return
        loading = viewModelScope.launch { installed.value = loadInstalledApps(getApplication()) }
    }

    /** Takes a sample every second while someone is watching, for one app or for everything. */
    fun liveSpeeds(uid: Int?): Flow<Live> = channelFlow {
        // The engine publishes every second only while its state is being watched.
        launch { EngineState.current.collect {} }
        var live = Live()
        val phone = PhoneMeter()
        while (true) {
            val state = EngineState.current.value
            val source = when {
                state.isRunning -> Source.LIMITER
                // A VPN's traffic would be counted twice.
                uid != null || network.value.otherVpn || !phone.isSupported -> Source.NONE
                else -> Source.PHONE
            }
            if (source != live.source) {
                live = Live(source)
                phone.reset()
            }
            val now = SystemClock.elapsedRealtime()
            val sample = when (source) {
                Source.NONE -> null
                Source.PHONE -> phone.sample(now)
                Source.LIMITER -> {
                    val traffic = if (uid == null) state.total else state.apps[uid] ?: Traffic()
                    Sample(now, traffic.downSpeed, traffic.upSpeed)
                }
            }
            if (sample != null) {
                val recent = live.samples.filter { now - it.atMillis <= HISTORY_MILLIS }
                live = live.copy(samples = recent + sample)
            }
            send(live)
            delay(1_000)
        }
    }

    private class PhoneMeter {
        private var last: Sample? = null  // holds totals

        val isSupported get() = TrafficStats.getTotalRxBytes() >= 0

        fun reset() {
            last = null
        }

        fun sample(now: Long): Sample? {
            val before = last
            val total = Sample(now, TrafficStats.getTotalRxBytes(), TrafficStats.getTotalTxBytes())
            last = total
            val millis = now - (before ?: return null).atMillis
            if (millis <= 0) return null
            // The totals drop when a network interface goes away.
            fun speed(now: Long, then: Long) = (now - then).coerceAtLeast(0) * 1000 / millis
            return Sample(now, speed(total.down, before.down), speed(total.up, before.up))
        }
    }

    companion object {
        const val HISTORY_MILLIS = 60_000L
    }
}
