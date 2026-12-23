package com.mazmk.speedbreaker

import android.net.ConnectivityManager
import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mazmk.speedbreaker.core.AppMode
import com.mazmk.speedbreaker.core.AppRule
import com.mazmk.speedbreaker.core.Config
import com.mazmk.speedbreaker.data.ConfigStore
import com.mazmk.speedbreaker.data.UsageStore
import com.mazmk.speedbreaker.networking.EngineState
import com.mazmk.speedbreaker.networking.SpeedBreakerVpnService
import com.mazmk.speedbreaker.networking.Status
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Checks the whole path on a real Android system: consent, service, tunnel, owner lookup, limits
 * and blocking. The shell (UID 2000) plays "another app", because our own app is outside the tunnel.
 *
 * Needs `e2e_test.py --server` running on a computer. See docs/TESTING.md.
 */
@RunWith(AndroidJUnit4::class)
class LimiterDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val store = ConfigStore.get(context)
    private val server =
        InstrumentationRegistry.getArguments().getString("server") ?: "10.0.2.2" // emulator's host

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(command),
        ).bufferedReader().use { it.readText() }

    // executeShellCommand() can't do pipes, so the probes live in a script.
    private val script = File(context.externalCacheDir, "probe.sh")

    private fun probe(kind: String, seconds: Int = 1): String =
        shell("sh ${script.path} $kind $server $seconds").trim().also { Log.i(TAG, "$kind: $it") }

    private fun downloadSpeed(seconds: Int): Long = probe("down", seconds).toLong() / seconds

    @Before
    fun setUp() {
        script.writeText(
            """
            case ${"$"}1 in
              down)
                (echo D; sleep ${"$"}3) |
                  (timeout ${"$"}3 nc ${"$"}2 8000 2>$PROBE_LOG
                   echo "nc ended with ${"$"}? at ${"$"}(date +%T)" >>$PROBE_LOG) | wc -c ;;
              up) (printf T; timeout ${"$"}3 cat /dev/zero) | timeout ${"$"}3 nc ${"$"}2 8000 ;;
              udp) (echo hello; sleep 1) | timeout 2 nc -u ${"$"}2 8000 ;;
              dns) ping -c 1 -W 1 one.one.one.one 2>&1 | head -n 1 ;;
            esac
            """.trimIndent() + "\n",
        )
        shell("appops set ${context.packageName} ACTIVATE_VPN allow")
        assertNull("VPN consent", VpnService.prepare(context))
        shell("am start -W -n ${context.packageName}/com.mazmk.speedbreaker.MainActivity")
        configure(Config(includeLocalNetwork = true))
    }

    @After
    fun tearDown() {
        SpeedBreakerVpnService.stop(context)
        waitFor(Status.OFF)
    }

    private fun waitFor(status: Status) = runBlocking {
        withTimeout(15_000) { EngineState.current.first { it.status == status } }
    }

    private fun configure(config: Config) = store.update { config.copy(enabled = it.enabled) }

    private fun start(config: Config) {
        configure(config)
        SpeedBreakerVpnService.start(context)
        waitFor(Status.ACTIVE)
        // Android applies the new routing a moment after establish() returns. A connection opened
        // in between is retried by the app, which would count as time without data here.
        Thread.sleep(3000)
    }

    private fun assertNear(label: String, expected: Long, actual: Long, tolerance: Double) {
        Log.i(TAG, "$label: configured $expected B/s, observed $actual B/s")
        val error = (actual - expected).toDouble() / expected
        assertTrue("$label: $actual B/s, expected $expected B/s", error in -tolerance..tolerance)
    }

    /**
     * Checks a download limit for all apps together. The system's own apps are online too and get
     * their share, so the shell may see less than the limit. The sum comes from the engine, whose
     * count for the shell must agree with what the shell received.
     */
    private fun checkGlobalDownload(label: String, limit: Long) = runBlocking {
        val samples = CopyOnWriteArrayList<Triple<Long, Long, Long>>() // time, all apps, shell
        val collector = launch(Dispatchers.Default) {
            EngineState.current.collect {
                val shell = it.apps[SHELL_UID]?.downTotal ?: 0
                samples += Triple(SystemClock.elapsedRealtime(), it.total.downTotal, shell)
            }
        }
        delay(2500) // the engine publishes once a second while someone is watching
        val before = samples.last().third
        val received = withContext(Dispatchers.IO) { probe("down", 10).toLong() }
        val duringProbe = samples.filter { it.third > before }
        delay(1500)
        collector.cancelAndJoin()

        val first = duringProbe.first()
        val last = duringProbe.last()
        val total = (last.second - first.second) * 1000 / (last.first - first.first)
        assertNear("$label, all apps", limit, total, 0.08)
        assertTrue("$label: shell got $received B in 10 s", received <= limit * 10 * 1.08)
        // Up to one 64 KB window can still be on its way when the probe is cut off.
        val counted = samples.last().third - before
        assertTrue("shell received $received B, engine counted $counted B",
            counted - received in -2_000..(65_536 * 2 + received / 50))
    }

    @Test
    fun globalLimitsHoldAndCanChange() {
        val free = downloadSpeed(3)
        assertTrue("needs a faster connection to the server: $free B/s", free > 3_000_000)

        start(Config(globalDown = 512_000, globalUp = 256_000, includeLocalNetwork = true))
        checkGlobalDownload("download", 512_000)
        val upload = probe("up", 10) // answered by the server after 6 s: [speed, total]
        // Other apps hardly send anything, but allow for them.
        val uploadSpeed = upload.trim('[').substringBefore('.').toLong()
        Log.i(TAG, "upload: configured 256000 B/s, observed $uploadSpeed B/s")
        assertTrue("upload: $uploadSpeed B/s", uploadSpeed in 180_000..277_000)

        store.update { it.copy(globalDown = 128_000) }
        checkGlobalDownload("download, new limit", 128_000)

        stopAndRecover(wait = 1000)
        val after = downloadSpeed(3)
        assertTrue("normal speed is back: $after B/s", after > 3_000_000)
    }

    /**
     * Stops the limiter and checks that another app gets data again, on a connection opened [wait]
     * milliseconds after the service said OFF.
     */
    private fun stopAndRecover(wait: Long = 0) {
        SpeedBreakerVpnService.stop(context)
        waitFor(Status.OFF)
        Thread.sleep(wait)
        val received = downloadSpeed(1)
        if (received == 0L) {
            Log.w(TAG, "no data $wait ms after stopping: ${shell("cat $PROBE_LOG").trim()}")
            listOf("ip rule", "ip route show table all", "ip addr").forEach { command ->
                shell(command).lines().forEach { Log.w(TAG, "$command: $it") }
            }
            Log.w(TAG, "next attempt got ${downloadSpeed(1)} B/s")
        }
        assertTrue("no internet $wait ms after stopping", received > 0)
    }

    @Test
    fun stoppingGivesTheInternetBackEveryTime() {
        var failures = 0
        repeat(STOPS) { round ->
            start(Config(globalDown = 128_000, includeLocalNetwork = true))
            assertTrue(downloadSpeed(1) > 0)
            try {
                stopAndRecover(wait = round % 5 * 400L)
            } catch (e: AssertionError) {
                failures++
                Log.w(TAG, "round $round", e)
            }
        }
        assertEquals("stops without internet afterwards, of $STOPS", 0, failures)
    }

    @Test
    fun oneAppCanBeLimited() {
        start(
            Config(
                apps = mapOf(SHELL to AppRule(AppMode.LIMITED, down = 256_000)),
                includeLocalNetwork = true,
            ),
        )
        assertNear("app download", 256_000, downloadSpeed(8), 0.08)
        // Proves that Android told us which app the connection belongs to.
        val traffic = runBlocking {
            withTimeout(5_000) { EngineState.current.first { SHELL_UID in it.apps } }
        }.apps.getValue(SHELL_UID)
        assertTrue("$traffic", traffic.downTotal > 1_500_000)

        // Stopping saves what was counted.
        val usage = UsageStore.get(context)
        fun recorded() = runBlocking { usage.byApp(0).first() }.find { it.app == SHELL }?.down ?: 0
        val before = recorded()
        SpeedBreakerVpnService.stop(context)
        waitFor(Status.OFF)
        Thread.sleep(500)
        assertTrue("history: ${recorded()} after $before", recorded() - before >= 1_500_000)
    }

    @Test
    fun quickSettingsTileTurnsTheLimiterOnAndOff() {
        configure(Config(globalDown = 256_000, includeLocalNetwork = true))
        val tile = "${context.packageName}/com.mazmk.speedbreaker.networking.LimiterTileService"
        shell("cmd statusbar add-tile $tile")
        Thread.sleep(2000)
        try {
            shell("cmd statusbar click-tile $tile")
            waitFor(Status.ACTIVE)
            Thread.sleep(3000)
            shell("cmd statusbar click-tile $tile")
            waitFor(Status.OFF)
        } finally {
            shell("cmd statusbar remove-tile $tile")
        }
    }

    @Test
    fun oneAppCanBeBlocked() {
        val network = context.getSystemService(ConnectivityManager::class.java)
        val servers = network.getLinkProperties(network.activeNetwork)?.dnsServers
        val lookupWithoutUs = probe("dns")
        Log.i(TAG, "DNS servers $servers")
        start(Config(includeLocalNetwork = true))
        assertTrue(downloadSpeed(2) > 0)
        assertEquals("hello", probe("udp"))
        assertTrue("lookup without speed-breaker: $lookupWithoutUs", lookupWithoutUs.startsWith(RESOLVED))
        val lookup = probe("dns")
        assertTrue(lookup, lookup.startsWith(RESOLVED))

        store.update { it.copy(apps = mapOf(SHELL to AppRule(AppMode.BLOCKED))) }
        Thread.sleep(2000) // moves to a new tunnel that holds only this app
        assertEquals("a blocked app downloaded something", 0L, downloadSpeed(3))
        assertEquals("", probe("udp"))

        store.update { it.copy(apps = emptyMap()) }
        Thread.sleep(2000)
        assertTrue("unblocked", downloadSpeed(2) > 0)
    }

    private companion object {
        const val TAG = "SpeedBreakerTest"
        const val SHELL = "com.android.shell"
        const val SHELL_UID = 2000
        const val STOPS = 5
        const val PROBE_LOG = "/data/local/tmp/speedbreaker-probe.log"
        const val RESOLVED = "PING one.one.one.one ("
    }
}
