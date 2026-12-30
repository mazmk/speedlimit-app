package com.mazmk.speedbreaker.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mazmk.speedbreaker.R

/** Fixed colours for download and upload, distinguishable with colour vision deficiencies. */
@Immutable
data class TrafficColors(val down: Color, val up: Color)

private val LightTraffic = TrafficColors(down = Color(0xFF257DE0), up = Color(0xFFF47230))
private val DarkTraffic = TrafficColors(down = Color(0xFF338CED), up = Color(0xFFE76624))

val LocalTrafficColors = staticCompositionLocalOf { LightTraffic }

/** The look of a painted speed breaker: yellow on asphalt. The same in the light and dark theme. */
object Road {
    val Paint = Color(0xFFFFCB2E)
    val Asphalt = Color(0xFF1B1E25)
    val AsphaltRaised = Color(0xFF2A2E37)
    val Groove = Color(0xFF363B46)
    val OnAsphalt = Color(0xFFF5F6F8)
    val OnAsphaltMuted = Color(0xFFABB2C0)

    /** For content on [Asphalt], which is dark in both themes. */
    val Traffic = TrafficColors(down = Color(0xFF4C9FF5), up = Color(0xFFF47A3A))
}

private val LightColors = lightColorScheme(
    primary = Road.Asphalt,
    onPrimary = Color.White,
    primaryContainer = Road.Asphalt,
    onPrimaryContainer = Road.OnAsphalt,
    secondary = Road.Asphalt,
    onSecondary = Color.White,
    secondaryContainer = Road.Paint,
    onSecondaryContainer = Road.Asphalt,
    tertiary = Color(0xFF1D5FAE),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFDCE9FA),
    onTertiaryContainer = Color(0xFF123A6B),
    error = Color(0xFFC4262E),
    onError = Color.White,
    errorContainer = Color(0xFFFBDFDD),
    onErrorContainer = Color(0xFF7A1218),
    background = Color(0xFFECEEF2),
    onBackground = Road.Asphalt,
    surface = Color(0xFFECEEF2),
    onSurface = Road.Asphalt,
    surfaceVariant = Color(0xFFE2E5EB),
    onSurfaceVariant = Color(0xFF575E6C),
    surfaceTint = Color.Transparent,
    outline = Color(0xFF7B8291),
    outlineVariant = Color(0xFFDADEE5),
    surfaceBright = Color.White,
    surfaceDim = Color(0xFFDADEE5),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFF1F3F6),
    surfaceContainerHighest = Color(0xFFE4E7ED),
)

private val DarkColors = darkColorScheme(
    primary = Road.Paint,
    onPrimary = Road.Asphalt,
    primaryContainer = Road.Paint,
    onPrimaryContainer = Road.Asphalt,
    secondary = Road.Paint,
    onSecondary = Road.Asphalt,
    secondaryContainer = Road.Paint,
    onSecondaryContainer = Road.Asphalt,
    tertiary = Color(0xFF9CC6F7),
    onTertiary = Color(0xFF0C2A4D),
    tertiaryContainer = Color(0xFF17324F),
    onTertiaryContainer = Color(0xFFD3E5FB),
    error = Color(0xFFFF8A84),
    onError = Color(0xFF50090D),
    errorContainer = Color(0xFF54191C),
    onErrorContainer = Color(0xFFFFDAD7),
    background = Color(0xFF0D0F13),
    onBackground = Color(0xFFECEEF2),
    surface = Color(0xFF0D0F13),
    onSurface = Color(0xFFECEEF2),
    surfaceVariant = Color(0xFF2A2E37),
    onSurfaceVariant = Color(0xFFA7AEBC),
    surfaceTint = Color.Transparent,
    outline = Color(0xFF7B8291),
    outlineVariant = Color(0xFF2F343E),
    surfaceBright = Color(0xFF2A2E37),
    surfaceDim = Color(0xFF0D0F13),
    surfaceContainerLowest = Color(0xFF0D0F13),
    surfaceContainerLow = Color(0xFF16191F),
    surfaceContainer = Color(0xFF16191F),
    surfaceContainerHigh = Color(0xFF22262E),
    surfaceContainerHighest = Color(0xFF2F343E),
)

/** Barlow is drawn after highway signs and number plates. */
private val Barlow = FontFamily(
    Font(R.font.barlow_regular, FontWeight.Normal),
    Font(R.font.barlow_medium, FontWeight.Medium),
    Font(R.font.barlow_semibold, FontWeight.SemiBold),
    Font(R.font.barlow_bold, FontWeight.Bold),
)

/** For amounts. Every digit is equally wide, so that they don't jump while they change. */
val NumberStyle = TextStyle(
    fontFamily = FontFamily(Font(R.font.barlow_condensed_semibold, FontWeight.SemiBold)),
    fontWeight = FontWeight.SemiBold,
    fontFeatureSettings = "tnum",
)

private val Type = Typography().run {
    fun TextStyle.barlow(weight: FontWeight) =
        copy(fontFamily = Barlow, fontWeight = weight, letterSpacing = 0.sp)
    copy(
        displayLarge = displayLarge.barlow(FontWeight.Bold),
        displayMedium = displayMedium.barlow(FontWeight.Bold),
        displaySmall = displaySmall.barlow(FontWeight.Bold),
        headlineLarge = headlineLarge.barlow(FontWeight.Bold),
        headlineMedium = headlineMedium.barlow(FontWeight.Bold),
        headlineSmall = headlineSmall.barlow(FontWeight.Bold),
        titleLarge = titleLarge.barlow(FontWeight.Bold),
        titleMedium = titleMedium.barlow(FontWeight.SemiBold).copy(fontSize = 17.sp),
        titleSmall = titleSmall.barlow(FontWeight.SemiBold).copy(fontSize = 15.sp),
        bodyLarge = bodyLarge.barlow(FontWeight.Medium),
        bodyMedium = bodyMedium.barlow(FontWeight.Normal).copy(fontSize = 15.sp),
        bodySmall = bodySmall.barlow(FontWeight.Normal).copy(fontSize = 13.sp),
        labelLarge = labelLarge.barlow(FontWeight.SemiBold).copy(fontSize = 15.sp),
        labelMedium = labelMedium.barlow(FontWeight.SemiBold).copy(fontSize = 13.sp),
        labelSmall = labelSmall.barlow(FontWeight.Medium).copy(fontSize = 12.sp),
    )
}

private val Rounded = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

@Composable
fun SpeedBreakerTheme(dark: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalTrafficColors provides if (dark) DarkTraffic else LightTraffic) {
        MaterialTheme(if (dark) DarkColors else LightColors, Rounded, Type, content)
    }
}
