package com.mazmk.speedbreaker.networking

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.mazmk.speedbreaker.core.Bytes
import com.mazmk.speedbreaker.core.Config
import com.mazmk.speedbreaker.core.EngineRules
import com.mazmk.speedbreaker.core.Routes
import com.mazmk.speedbreaker.core.TunnelPlan
import com.mazmk.speedbreaker.core.UsageMeter
import com.mazmk.speedbreaker.data.ConfigStore
import com.mazmk.speedbreaker.data.UsageStore
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Owns the tunnel and the engine. Everything here runs on the main thread, except the engine's
 * callbacks.
 *
 * If anything goes wrong the tunnel is closed, which gives every app its normal internet back.
 */
class SpeedBreakerVpnService : VpnService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val store by lazy { ConfigStore.get(this) }
    private val usage by lazy { UsageStore.get(this) }
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }

    private var engine: NativeEngine? = null
    private var plan: TunnelPlan? = null
    private var work: Job? = null
    private var network: Network? = null
    private var dnsServers = emptyList<String>()
    private var watchingSystem = false
    private var meter = UsageMeter()
    private var usageSavedAt = 0L

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            store.update { it.copy(enabled = false) }
            shutDown()
            return START_NOT_STICKY
        }
        // Required within seconds of startForegroundService(), even if we stop again right away.
        showNotification()
        when (intent?.action) {
            // Android restarted us after a crash or a kill.
            null -> if (!store.config.value.enabled) {
                shutDown()
                return START_NOT_STICKY
            } else if (keepsCrashing()) {
                fail(Problem.KEEPS_CRASHING)
                return START_NOT_STICKY
            }
            // Always-on VPN, at boot or when the user turns it on.
            SERVICE_INTERFACE -> store.update { it.copy(enabled = true) }
        }
        if (work == null) start()
        return START_STICKY
    }

    private fun start() {
        EngineState.mutable.value = EngineState(Status.STARTING)
        meter = UsageMeter()
        usageSavedAt = SystemClock.elapsedRealtime()
        // The callback reports the same shortly, but the first lookups shouldn't have to wait.
        network = connectivity.activeNetwork?.takeIf {
            connectivity.getNetworkCapabilities(it)
                ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) == true
        }
        dnsServers = connectivity.getLinkProperties(network).dnsAddresses()
        watchSystem()
        work = scope.launch {
            launch {
                store.config.collect { config -> if (config.enabled) apply(config) else shutDown() }
            }
            launch { publishCounters() }
        }
    }

    // --- Tunnel and rules -----------------------------------------------------------------------

    private fun apply(config: Config) {
        val uids = config.apps.keys.associateWith(::uidOf)
        val rules = EngineRules.from(config, uids::get)
        val nextPlan = TunnelPlan.from(config, isLockdownEnabled) { uids[it] != null }
        val running = engine
        if (running != null && nextPlan == plan) {
            running.setRules(rules)
            return
        }
        // With a tunnel already up, Android hands over to the new one without a gap.
        val tunnel = try {
            establish(nextPlan)
        } catch (e: Exception) {
            Log.e(TAG, "establish failed", e)
            fail(Problem.TUNNEL_REFUSED)
            return
        }
        if (tunnel == null) {  // the user withdrew consent, or never gave it
            stopWith(EngineState(Status.PERMISSION_REQUIRED))
            return
        }
        plan = nextPlan
        if (running != null) {
            running.setRules(rules)
            running.replaceTunnel(tunnel.detachFd())
        } else {
            engine = NativeEngine(
                tunnel.detachFd(), MTU, VIRTUAL_DNS, dnsServers, rules, Callbacks(),
            )
        }
        publishStatus()
    }

    private fun establish(plan: TunnelPlan): ParcelFileDescriptor? {
        val builder = Builder()
            .setSession(getString(R.string.speedbreaker_vpn_name))
            .setMtu(MTU)
            .addAddress(TUNNEL_V4, 32)
            .addAddress(TUNNEL_V6, 128)
            .setMetered(false)  // follow the real network instead of always counting as metered
        VIRTUAL_DNS.forEach { builder.addDnsServer(it).addRoute(it, 32) }
        Routes.ipv4(plan.includeLocalNetwork).forEach { builder.addRoute(it.address, it.prefix) }
        Routes.ipv6(plan.includeLocalNetwork).forEach { builder.addRoute(it.address, it.prefix) }
        when (plan) {
            // Our own sockets carry everyone's traffic and must not loop back.
            is TunnelPlan.AllApps -> builder.addDisallowedApplication(packageName)
            is TunnelPlan.OnlyApps -> plan.packages.forEach(builder::addAllowedApplication)
        }
        openAppIntent()?.let(builder::setConfigureIntent)
        // Never allowBypass(): it would let apps step around their limits.
        return builder.establish()
    }

    private fun uidOf(packageName: String): Int? = try {
        packageManager.getPackageUid(packageName, 0)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    private inner class Callbacks : NativeEngine.Callbacks {
        override fun lookupUid(
            protocol: Int,
            local: ByteArray,
            localPort: Int,
            remote: ByteArray,
            remotePort: Int,
        ): Int = connectivity.getConnectionOwnerUid(
            protocol,
            InetSocketAddress(InetAddress.getByAddress(local), localPort),
            InetSocketAddress(InetAddress.getByAddress(remote), remotePort),
        )

        override fun protect(fd: Int): Boolean = this@SpeedBreakerVpnService.protect(fd)

        override fun onFatal(reason: String) {
            Log.e(TAG, "engine failed: $reason")
            scope.launch(Dispatchers.Main) { if (engine != null) fail(Problem.ENGINE_FAILED) }
        }
    }

    // --- Counters and watchdog ------------------------------------------------------------------

    private suspend fun publishCounters() {
        var previous: NativeEngine.Counters? = null
        var previousAt = 0L
        while (true) {
            // Every second while a screen shows the numbers, and otherwise just often enough to
            // notice a stalled engine.
            val watched = EngineState.mutable.subscriptionCount
            if (watched.value > 0) {
                delay(1000)
            } else {
                withTimeoutOrNull(WATCHDOG_MILLIS) { watched.first { it > 0 } }
            }
            val engine = engine ?: continue
            val counters = withContext(Dispatchers.IO) { engine.counters(STALL_MILLIS) }
            if (this.engine !== engine) continue
            if (counters == null) {
                fail(Problem.ENGINE_STALLED)
                return
            }
            val now = SystemClock.elapsedRealtime()
            publish(counters, previous, now - previousAt)
            meter.update(counters)
            if (now - usageSavedAt >= SAVE_USAGE_MILLIS) {
                usageSavedAt = now
                saveUsage()
            }
            previous = counters
            previousAt = now
        }
    }

    private fun publish(
        counters: NativeEngine.Counters,
        previous: NativeEngine.Counters?,
        millis: Long,
    ) {
        val before = previous?.apps?.associateBy { it.uid }
        fun speed(now: Long, then: Long?) =
            if (before == null || millis <= 0) 0 else (now - (then ?: 0)) * 1000 / millis
        val apps = counters.apps.associate { app ->
            val old = before?.get(app.uid)
            app.uid to Traffic(
                speed(app.down, old?.down), speed(app.up, old?.up), app.down, app.up, app.refused,
            )
        }
        val total = apps.values.fold(Traffic()) { a, b ->
            Traffic(
                a.downSpeed + b.downSpeed,
                a.upSpeed + b.upSpeed,
                a.downTotal + b.downTotal,
                a.upTotal + b.upTotal,
                a.refused + b.refused,
            )
        }
        EngineState.mutable.value = EngineState.mutable.value.copy(total = total, apps = apps)
    }

    private fun UsageMeter.update(counters: NativeEngine.Counters) =
        update(counters.apps.associate { it.uid to Bytes(it.down, it.up) })

    private fun saveUsage() {
        val byApp = mutableMapOf<String, Bytes>()
        for ((uid, bytes) in meter.drain()) {
            val app = appOf(uid)
            byApp[app] = (byApp[app] ?: Bytes(0, 0)) + bytes
        }
        usage.add(byApp)
    }

    /** Apps that share a UID can't be told apart, so one of them stands for all. */
    private fun appOf(uid: Int): String {
        if (uid == EngineState.UNIDENTIFIED) return UsageStore.UNIDENTIFIED
        val packages = packageManager.getPackagesForUid(uid)?.sorted() ?: return UsageStore.SYSTEM
        val rules = store.config.value.apps
        return packages.firstOrNull { it in rules } ?: packages.first()
    }

    private fun publishStatus() {
        if (engine == null) return
        val status = if (network == null) Status.WAITING_FOR_NETWORK else Status.ACTIVE
        EngineState.mutable.value = EngineState.mutable.value.copy(
            status = status,
            problem = null,
            measuresAllApps = plan is TunnelPlan.AllApps,
            lockdown = isLockdownEnabled,
        )
    }

    // --- Things that change around us -----------------------------------------------------------

    // Asks for the best network that isn't a VPN. The app's plain "default network" won't do: after
    // the tunnel is up, its DNS servers can turn into the tunnel's own.
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(changed: Network, properties: LinkProperties) {
            val reported = properties.dnsAddresses()
            scope.launch(Dispatchers.Main) {
                // A network that is still being set up may not have any DNS servers yet.
                val servers = reported.ifEmpty { dnsServers }
                val moved = network != null && network != changed
                if (network == changed && servers == dnsServers) return@launch
                network = changed
                dnsServers = servers
                engine?.onNetworkChanged(servers, moved)
                publishStatus()
            }
        }

        override fun onLost(lost: Network) {
            scope.launch(Dispatchers.Main) {
                if (network != lost) return@launch
                network = null
                engine?.onNetworkChanged(dnsServers, true)
                publishStatus()
            }
        }
    }

    private fun LinkProperties?.dnsAddresses(): List<String> =
        this?.dnsServers.orEmpty().mapNotNull { it.hostAddress }

    // An app that is reinstalled gets a new UID.
    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val changed = intent.data?.schemeSpecificPart
            val config = store.config.value
            if (config.enabled && work != null && changed in config.apps) {
                plan = null  // the tunnel's list of apps is by UID, so it has to be built again
                apply(config)
            }
        }
    }

    private fun watchSystem() {
        if (watchingSystem) return
        watchingSystem = true
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            connectivity.registerBestMatchingNetworkCallback(
                request, networkCallback, Handler(Looper.getMainLooper()),
            )
        } else {
            connectivity.requestNetwork(request, networkCallback)
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(
            this, packageReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    // --- Stopping -------------------------------------------------------------------------------

    /** Another VPN took over, or the user disconnected us in the system settings. */
    override fun onRevoke() {
        store.update { it.copy(enabled = false) }
        fail(Problem.ANOTHER_VPN)
    }

    override fun onDestroy() {
        if (work != null || engine != null) shutDown()
        scope.cancel()
        super.onDestroy()
    }

    private fun fail(problem: Problem) {
        store.update { it.copy(enabled = false) }
        stopWith(EngineState(Status.ERROR, problem))
        notifyProblem()
    }

    private fun shutDown() = stopWith(EngineState(Status.OFF))

    private fun stopWith(state: EngineState) {
        val running = engine
        engine = null
        plan = null
        if (running != null) {
            if (state.problem != Problem.ENGINE_STALLED) {
                running.counters(LAST_COUNT_MILLIS)?.let { meter.update(it) }
            }
            saveUsage()
        }
        running?.close()  // closes the tunnel, so normal networking is back when this returns
        if (watchingSystem) {
            watchingSystem = false
            connectivity.unregisterNetworkCallback(networkCallback)
            unregisterReceiver(packageReceiver)
        }
        network = null
        // Another VPN can only take over after the user has turned the setting off.
        val lockdown = EngineState.mutable.value.lockdown && state.problem != Problem.ANOTHER_VPN
        EngineState.mutable.value = state.copy(lockdown = lockdown)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
        val finished = work
        work = null
        finished?.cancel()
    }

    /** More than three restarts in five minutes. */
    private fun keepsCrashing(): Boolean {
        val preferences = getSharedPreferences("restarts", MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val recent = preferences.getString("times", "").orEmpty().split(',')
            .mapNotNull { it.toLongOrNull() }
            .filter { now - it in 0..RESTART_WINDOW_MILLIS } + now
        preferences.edit().putString("times", recent.joinToString(",")).apply()
        return recent.size > MAX_RESTARTS
    }

    // --- Notifications --------------------------------------------------------------------------

    private fun openAppIntent(): PendingIntent? =
        packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE)
        }

    private fun notification(text: Int): NotificationCompat.Builder {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                getString(R.string.speedbreaker_channel),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.speedbreaker_ic_notification)
            .setContentTitle(getString(R.string.speedbreaker_vpn_name))
            .setContentText(getString(text))
            .setContentIntent(openAppIntent())
    }

    private fun showNotification() {
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, SpeedBreakerVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val notification: Notification = notification(R.string.speedbreaker_running)
            .addAction(0, getString(R.string.speedbreaker_stop), stop)
            .setOngoing(true)
            .build()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
        } else {
            0
        }
        ServiceCompat.startForeground(this, RUNNING_ID, notification, type)
    }

    private fun notifyProblem() {
        val notification = notification(R.string.speedbreaker_stopped).setAutoCancel(true).build()
        getSystemService(NotificationManager::class.java).notify(PROBLEM_ID, notification)
    }

    companion object {
        private const val TAG = "SpeedBreaker"
        private const val ACTION_START = "com.mazmk.speedbreaker.START"
        private const val ACTION_STOP = "com.mazmk.speedbreaker.STOP"
        private const val CHANNEL = "status"
        private const val RUNNING_ID = 1
        private const val PROBLEM_ID = 2

        private const val MTU = 1500
        private const val TUNNEL_V4 = "10.111.222.1"
        private const val TUNNEL_V6 = "fd6d:617a:6d6b::1"

        /** Stand-ins for the network's own DNS servers, so changing network needs no new tunnel. */
        private val VIRTUAL_DNS = listOf("10.111.222.2", "10.111.222.3")

        private const val STALL_MILLIS = 5_000
        private const val WATCHDOG_MILLIS = 30_000L
        private const val LAST_COUNT_MILLIS = 200
        private const val SAVE_USAGE_MILLIS = 60_000L
        private const val MAX_RESTARTS = 3
        private const val RESTART_WINDOW_MILLIS = 5 * 60_000L

        /** VPN consent must have been given, see [VpnService.prepare]. */
        fun start(context: Context) {
            ConfigStore.get(context).update { it.copy(enabled = true) }
            ContextCompat.startForegroundService(
                context,
                Intent(context, SpeedBreakerVpnService::class.java).setAction(ACTION_START),
            )
        }

        /** The running service watches the configuration and closes the tunnel. */
        fun stop(context: Context) {
            ConfigStore.get(context).update { it.copy(enabled = false) }
        }
    }
}
