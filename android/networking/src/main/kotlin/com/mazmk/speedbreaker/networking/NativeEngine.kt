package com.mazmk.speedbreaker.networking

import com.mazmk.speedbreaker.core.EngineRules

/** Kotlin side of the C++ packet engine. See engine.h for what each call does. */
internal class NativeEngine(
    tunFd: Int,
    mtu: Int,
    virtualDns: List<String>,
    dnsServers: List<String>,
    rules: EngineRules,
    callbacks: Callbacks,
) : AutoCloseable {

    /** Called on engine threads. */
    interface Callbacks {
        /** The addresses are 4 or 16 bytes. Returns -1 if the owner isn't known. */
        fun lookupUid(protocol: Int, local: ByteArray, localPort: Int, remote: ByteArray, remotePort: Int): Int
        fun protect(fd: Int): Boolean

        /** Must not call back into the engine from the same thread. */
        fun onFatal(reason: String)
    }

    data class AppCounters(val uid: Int, val down: Long, val up: Long, val refused: Long)
    data class Counters(
        val droppedDatagrams: Long,
        val tcpFlows: Int,
        val udpFlows: Int,
        val apps: List<AppCounters>,
    )

    // The lock keeps close() from freeing the engine under a running call.
    private var handle = nativeStart(
        tunFd, mtu, virtualDns.toTypedArray(), dnsServers.toTypedArray(), rules.encode(), callbacks,
    )

    @Synchronized
    fun setRules(rules: EngineRules) {
        if (handle != 0L) nativeSetRules(handle, rules.encode())
    }

    /** Takes ownership of [tunFd]. */
    @Synchronized
    fun replaceTunnel(tunFd: Int) {
        check(handle != 0L)
        nativeReplaceTunnel(handle, tunFd)
    }

    @Synchronized
    fun onNetworkChanged(dnsServers: List<String>, resetFlows: Boolean) {
        if (handle != 0L) nativeOnNetworkChanged(handle, dnsServers.toTypedArray(), resetFlows)
    }

    /** Null if the engine doesn't answer, which means it is stalled. */
    @Synchronized
    fun counters(timeoutMillis: Int): Counters? {
        if (handle == 0L) return null
        val raw = nativeStats(handle, timeoutMillis) ?: return null
        val apps = (3 until raw.size step 4).map {
            AppCounters(raw[it].toInt(), raw[it + 1], raw[it + 2], raw[it + 3])
        }
        return Counters(raw[0], raw[1].toInt(), raw[2].toInt(), apps)
    }

    @Synchronized
    override fun close() {
        if (handle != 0L) nativeStop(handle)
        handle = 0
    }

    private external fun nativeStart(
        tunFd: Int,
        mtu: Int,
        virtualDns: Array<String>,
        dnsServers: Array<String>,
        rules: LongArray,
        callbacks: Callbacks,
    ): Long

    private external fun nativeSetRules(handle: Long, rules: LongArray)
    private external fun nativeReplaceTunnel(handle: Long, tunFd: Int)
    private external fun nativeOnNetworkChanged(handle: Long, dnsServers: Array<String>, resetFlows: Boolean)
    private external fun nativeStats(handle: Long, timeoutMillis: Int): LongArray?
    private external fun nativeStop(handle: Long)

    private companion object {
        init {
            System.loadLibrary("speedbreaker")
        }
    }
}
