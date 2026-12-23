package com.mazmk.speedbreaker.networking

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import com.mazmk.speedbreaker.data.ConfigStore

/** Turns the limiter back on after the phone restarted or the app was updated. */
class RestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val store = ConfigStore.get(context)
        // With Always-on VPN, Android may have started the service already.
        if (!store.config.value.enabled || EngineState.current.value.isRunning) return
        val wanted = when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> store.config.value.startAfterRestart
            Intent.ACTION_MY_PACKAGE_REPLACED -> true
            else -> return
        }
        // Without consent, for example because another VPN was used last, only the user can start it.
        if (wanted && VpnService.prepare(context) == null) {
            SpeedBreakerVpnService.start(context)
        } else {
            store.update { it.copy(enabled = false) }
        }
    }
}
