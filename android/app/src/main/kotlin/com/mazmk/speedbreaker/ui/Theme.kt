package com.mazmk.speedbreaker.ui

import android.os.Build
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/** Fixed colours for download and upload, distinguishable with colour vision deficiencies. */
@Immutable
data class TrafficColors(val down: Color, val up: Color)

private val LightTraffic = TrafficColors(down = Color(0xFF257DE0), up = Color(0xFFF47230))
private val DarkTraffic = TrafficColors(down = Color(0xFF338CED), up = Color(0xFFE76624))

val LocalTrafficColors = staticCompositionLocalOf { LightTraffic }

@Composable
fun SpeedBreakerTheme(dark: Boolean, content: @Composable () -> Unit) {
    val colors = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    CompositionLocalProvider(LocalTrafficColors provides if (dark) DarkTraffic else LightTraffic) {
        MaterialTheme(colorScheme = colors, content = content)
    }
}
