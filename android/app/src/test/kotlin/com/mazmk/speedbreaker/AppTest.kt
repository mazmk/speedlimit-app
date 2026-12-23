package com.mazmk.speedbreaker

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mazmk.speedbreaker.core.AppMode
import com.mazmk.speedbreaker.core.AppRule
import com.mazmk.speedbreaker.core.Bytes
import com.mazmk.speedbreaker.core.Config
import com.mazmk.speedbreaker.networking.EngineState
import com.mazmk.speedbreaker.networking.Problem
import com.mazmk.speedbreaker.networking.Status
import com.mazmk.speedbreaker.networking.Traffic
import com.mazmk.speedbreaker.ui.SpeedBreakerApp
import com.mazmk.speedbreaker.ui.SpeedBreakerTheme
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config as Setup
import org.robolectric.annotation.GraphicsMode

/** Uses the whole interface without a real engine. Pictures of the screens end up in build/screens. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppTest {
    @get:Rule
    val compose = createComposeRule()

    private val application =
        InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
    private val viewModel by lazy { AppViewModel(application) }
    private var consentNeeded = false
    private var started = 0
    private var stopped = 0

    // Only the service may change this, so it isn't visible to the app.
    @Suppress("UNCHECKED_CAST")
    private val engine = EngineState.Companion::class.java.methods
        .first { it.name.startsWith("getMutable") }
        .invoke(EngineState.Companion) as MutableStateFlow<EngineState>

    private fun install(name: String, label: String, uid: Int, flags: Int = 0, icon: Boolean = true) {
        val packages = shadowOf(application.packageManager)
        packages.installPackage(
            PackageInfo().apply {
                packageName = name
                requestedPermissions = arrayOf(Manifest.permission.INTERNET)
                applicationInfo = ApplicationInfo().apply {
                    packageName = name
                    this.uid = uid
                    this.flags = flags
                    nonLocalizedLabel = label
                }
            },
        )
        if (icon) {
            val activity = ComponentName(name, "$name.Main")
            packages.addActivityIfNotPresent(activity)
            packages.addIntentFilterForActivity(
                activity,
                IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) },
            )
        }
    }

    @BeforeTest
    fun setUp() {
        viewModel.store.update { Config() }
        engine.value = EngineState()
        install("video", "Video", 10_001)
        install("photos", "Photos", 10_002)
        install("chat", "Chat", 10_003)
        install("backup", "Backup service", 10_004, ApplicationInfo.FLAG_SYSTEM, icon = false)
        viewModel.refreshApps()
    }

    @AfterTest
    fun tearDown() {
        engine.value = EngineState()
    }

    private fun show(dark: Boolean = false) = compose.setContent {
        SpeedBreakerTheme(dark) {
            SpeedBreakerApp(viewModel, { consentNeeded }, { started++ }, { stopped++ })
        }
    }

    private fun picture(name: String) {
        compose.waitForIdle()
        val file = File("build/screens/$name.png").apply { parentFile?.mkdirs() }
        file.outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 90, it)
        }
    }

    private fun open(tab: String) = compose.onNode(hasText(tab) and hasClickAction()).performClick()
    private fun scrollTo(text: String) =
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text))

    private fun waitForApps() = compose.waitUntil(5_000) { viewModel.apps.value != null }

    private fun runEngine(state: (Long) -> EngineState = { running() }) {
        engine.value = state(0)
    }

    private fun running(down: Long = 498_000, up: Long = 61_000, all: Boolean = true) = EngineState(
        Status.ACTIVE,
        measuresAllApps = all,
        total = Traffic(down, up, 48_200_000, 3_100_000),
        apps = mapOf(
            10_001 to Traffic(down * 2 / 3, up / 4, 40_000_000, 500_000),
            10_002 to Traffic(down / 3, up * 3 / 4, 8_200_000, 2_600_000),
            10_003 to Traffic(refused = 12),
        ),
    )

    private val rules = Config(
        enabled = true,
        globalDown = 512_000,
        globalUp = 128_000,
        apps = mapOf(
            "video" to AppRule(AppMode.LIMITED, down = 256_000, up = 1_000_000),
            "chat" to AppRule(AppMode.BLOCKED),
        ),
    )

    @Test
    fun switchAsksForConsentFirst() {
        consentNeeded = true
        show()
        compose.onNode(isToggleable()).assertIsOff().performClick()
        compose.onNodeWithText("How speed-breaker works").assertIsDisplayed()
        assertEquals(0, started)
        compose.onNodeWithText("Continue").performClick()
        assertEquals(1, started)
        // Only the engine's own state may turn the switch on.
        compose.onNode(isToggleable()).assertIsOff()
        runEngine()
        compose.onNode(isToggleable()).assertIsOn().performClick()
        assertEquals(1, stopped)
    }

    @Test
    fun limitsForAllAppsCanBeSetAndRemoved() {
        show()
        scrollTo("Download limit")
        compose.onNodeWithText("Download limit").performClick()
        compose.onNodeWithText("512 KB/s").performClick()
        compose.waitForIdle()
        assertEquals(512_000, viewModel.store.config.value.globalDown)
        compose.onNodeWithText("Download limit").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("3")
        compose.onNodeWithText("Set limit").performClick()  // below the minimum, so it does nothing
        assertEquals(512_000, viewModel.store.config.value.globalDown)
        compose.onNode(hasSetTextAction()).performTextInput("33")
        picture("limit-sheet")
        compose.onNodeWithText("Set limit").performClick()
        compose.waitForIdle()
        assertEquals(333_000, viewModel.store.config.value.globalDown)
    }

    @Test
    fun appCanBeBlockedLimitedAndRestored() {
        show()
        waitForApps()
        open("Apps")
        compose.onNodeWithText("Backup service").assertDoesNotExist()
        compose.onNodeWithText("Chat").performClick()
        compose.onNode(hasText("Blocked") and hasClickAction()).performClick()
        compose.waitForIdle()
        assertEquals(AppRule(AppMode.BLOCKED), viewModel.store.config.value.apps["chat"])
        compose.onNodeWithText("Blocked when the limiter is on").assertIsDisplayed()

        compose.onNode(hasText("Limited") and hasClickAction()).performClick()
        compose.onNodeWithText("Upload limit").performClick()
        compose.onNodeWithText("64 KB/s").performClick()
        compose.waitForIdle()
        val limited = AppRule(AppMode.LIMITED, up = 64_000)
        assertEquals(limited, viewModel.store.config.value.apps["chat"])

        compose.onNode(hasText("Normal") and hasClickAction()).performClick()
        compose.waitForIdle()
        val normal = viewModel.store.config.value.apps.getValue("chat")
        assertFalse(normal.isRestricting)
        assertEquals("the limit is kept for later", 64_000L, normal.up)
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Photos").assertIsDisplayed()
    }

    private fun assertEquals(why: String, expected: Any?, actual: Any?) =
        assertEquals(expected, actual, why)

    @Test
    fun appsCanBeFound() {
        show()
        waitForApps()
        open("Apps")
        compose.onNode(hasSetTextAction()).performTextInput("pho")
        compose.onNodeWithText("Photos").assertIsDisplayed()
        compose.onNodeWithText("Video").assertDoesNotExist()
        compose.onNodeWithContentDescription("Clear search").performClick()
        compose.onNodeWithText("Show system apps").performClick()
        compose.onNodeWithText("Backup service").assertIsDisplayed()
    }

    @Test
    fun resetNeedsAnAnswer() {
        viewModel.store.update { rules }
        show()
        open("Settings")
        scrollTo("Reset configuration")
        compose.onNodeWithText("Reset configuration").performClick()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(rules, viewModel.store.config.value)
        compose.onNodeWithText("Reset configuration").performClick()
        compose.onNodeWithText("Reset").performClick()
        compose.waitForIdle()
        assertEquals(Config(), viewModel.store.config.value)
    }

    @Test
    fun failuresAreExplained() {
        engine.value = EngineState(Status.ERROR, Problem.ANOTHER_VPN)
        show()
        compose.onNode(hasText("Another VPN took over", substring = true)).assertIsDisplayed()
        compose.onNode(isToggleable()).assertIsOff()
        engine.value = EngineState(lockdown = true)
        compose.onNodeWithText("Open VPN settings").assertIsDisplayed()
        picture("dashboard-lockdown")
    }

    private fun useHistory() {
        val now = System.currentTimeMillis()
        for (hour in 0L..200L) {
            val amount = 1_000_000L * (5 + hour * 7919 % 60)
            viewModel.usage.add(
                mapOf(
                    "video" to Bytes(amount * 2, amount / 9),
                    "photos" to Bytes(amount / 3, amount),
                    "system" to Bytes(amount / 20, amount / 50),
                ),
                now - hour * 3_600_000,
            )
        }
    }

    private fun tour(prefix: String, dark: Boolean) {
        viewModel.store.update { rules }
        useHistory()
        runEngine()
        show(dark)
        waitForApps()
        // A minute of changing traffic. The graph takes one sample a second.
        for (second in 1..60L) {
            val down = 380_000 + second * 104_729 % 132_000
            engine.value = running(down, 20_000 + second * 7_919 % 90_000)
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(1))
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()
        }
        picture("$prefix-dashboard")
        scrollTo("Network")
        picture("$prefix-dashboard-end")
        open("Apps")
        picture("$prefix-apps")
        compose.onNodeWithText("Video").performClick()
        picture("$prefix-app")
        open("Activity")
        compose.onNodeWithText("7 days").performClick()
        compose.waitUntil(5_000) {
            runCatching { scrollTo("By app") }.isSuccess
        }
        picture("$prefix-activity-end")
        scrollTo("Right now")
        picture("$prefix-activity")
        open("Settings")
        picture("$prefix-settings")
        scrollTo("Your data")
        picture("$prefix-settings-middle")
        scrollTo("Open-source licences")
        picture("$prefix-settings-end")
    }

    @Test
    fun tourInLight() = tour("light", dark = false)

    @Test
    fun tourInDark() = tour("dark", dark = true)

    @Test
    @Setup(qualifiers = "w320dp-h568dp-xhdpi", fontScale = 1.5f)
    fun tourOnASmallPhoneWithLargeText() = tour("small", dark = false)

    @Test
    @Setup(qualifiers = "w1000dp-h700dp-land-mdpi")
    fun tourOnATablet() = tour("tablet", dark = false)
}
