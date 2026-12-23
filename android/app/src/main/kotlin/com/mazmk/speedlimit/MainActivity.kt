package com.mazmk.speedlimit

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mazmk.speedlimit.core.Theme
import com.mazmk.speedlimit.networking.SpeedLimitVpnService
import com.mazmk.speedlimit.ui.SpeedLimitApp
import com.mazmk.speedlimit.ui.SpeedLimitTheme

class MainActivity : ComponentActivity() {
    private val viewModel: AppViewModel by viewModels()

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
        setContent {
            val config by viewModel.store.config.collectAsStateWithLifecycle()
            val dark = when (config.theme) {
                Theme.SYSTEM -> isSystemInDarkTheme()
                Theme.LIGHT -> false
                Theme.DARK -> true
            }
            LaunchedEffect(dark) {
                val style = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
                enableEdgeToEdge(style, style)
            }
            SpeedLimitTheme(dark) {
                SpeedLimitApp(
                    viewModel,
                    needsConsent = { VpnService.prepare(this) != null },
                    onStart = ::startLimiter,
                    onStop = { SpeedLimitVpnService.stop(this) },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.refreshApps()  // apps may have been installed or removed in the meantime
    }

    private fun startLimiter() {
        val permission = Manifest.permission.POST_NOTIFICATIONS
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, permission) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationConsent.launch(permission)
        } else {
            askForVpn()
        }
    }

    private fun askForVpn() {
        val intent = VpnService.prepare(this)
        if (intent == null) SpeedLimitVpnService.start(this) else vpnConsent.launch(intent)
    }
}
