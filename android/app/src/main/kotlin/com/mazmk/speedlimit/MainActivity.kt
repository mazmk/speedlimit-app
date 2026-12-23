package com.mazmk.speedlimit

import android.Manifest
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.mazmk.speedlimit.data.ConfigStore
import com.mazmk.speedlimit.networking.SpeedLimitVpnService

class MainActivity : ComponentActivity() {
    private val vpnConsent =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) SpeedLimitVpnService.start(this)
        }

    // The limiter works without it. Only the notification with its Stop button would be missing.
    private val notificationConsent =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { askForVpn() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val store = ConfigStore.get(this)
        setContent {
            SpeedLimitTheme {
                MainScreen(
                    store = store,
                    needsConsent = { VpnService.prepare(this) != null },
                    onStart = ::startLimiter,
                    onStop = { SpeedLimitVpnService.stop(this) },
                )
            }
        }
    }

    private fun startLimiter() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationConsent.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            askForVpn()
        }
    }

    private fun askForVpn() {
        val intent = VpnService.prepare(this)
        if (intent == null) SpeedLimitVpnService.start(this) else vpnConsent.launch(intent)
    }
}

@Composable
private fun SpeedLimitTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val colors = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = colors, content = content)
}
