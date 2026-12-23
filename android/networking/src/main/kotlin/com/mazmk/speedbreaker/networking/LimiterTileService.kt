package com.mazmk.speedbreaker.networking

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** The switch in the quick settings. */
class LimiterTileService : TileService() {
    private var watching: Job? = null

    override fun onStartListening() {
        watching?.cancel()
        watching = CoroutineScope(Dispatchers.Main).launch {
            EngineState.current.map { it.status }.distinctUntilChanged().collect(::show)
        }
    }

    override fun onStopListening() {
        watching?.cancel()
    }

    private fun show(status: Status) {
        val tile = qsTile ?: return
        val running = EngineState.current.value.isRunning
        tile.state = if (running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = getString(
            when {
                running -> R.string.speedbreaker_tile_on
                status == Status.ERROR -> R.string.speedbreaker_tile_stopped
                else -> R.string.speedbreaker_tile_off
            },
        )
        tile.updateTile()
    }

    override fun onClick() {
        when {
            EngineState.current.value.isRunning -> SpeedBreakerVpnService.stop(this)
            VpnService.prepare(this) == null -> SpeedBreakerVpnService.start(this)
            else -> openApp()  // it explains the VPN permission and asks for it
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")  // the replacement needs Android 14
    private fun openApp() {
        val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(
                PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE),
            )
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}
