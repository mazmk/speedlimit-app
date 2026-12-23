package com.mazmk.speedbreaker.core

import java.math.BigInteger
import java.net.InetAddress

data class Route(val address: String, val prefix: Int)

/** Routes for the tunnel. The local ranges are left out by routing everything around them. */
object Routes {
    private val LOCAL_V4 = listOf(
        Route("10.0.0.0", 8),
        Route("172.16.0.0", 12),
        Route("192.168.0.0", 16),
        Route("169.254.0.0", 16),
    )
    private val NEVER_V4 = listOf(Route("0.0.0.0", 8), Route("127.0.0.0", 8), Route("224.0.0.0", 3))
    private val LOCAL_V6 = listOf(Route("fc00::", 7))
    private val NEVER_V6 = listOf(Route("fe80::", 10), Route("ff00::", 8))

    fun ipv4(includeLocalNetwork: Boolean): List<Route> =
        everythingExcept(32, if (includeLocalNetwork) NEVER_V4 else NEVER_V4 + LOCAL_V4)

    fun ipv6(includeLocalNetwork: Boolean): List<Route> =
        everythingExcept(128, if (includeLocalNetwork) NEVER_V6 else NEVER_V6 + LOCAL_V6)

    /** Splits the address space in halves until each part is wholly inside or outside. */
    internal fun everythingExcept(bits: Int, excluded: List<Route>): List<Route> {
        val ranges = excluded.map { number(it.address) to it.prefix }
        val result = mutableListOf<Route>()
        fun visit(start: BigInteger, prefix: Int) {
            fun covers(outer: Pair<BigInteger, Int>, inner: Pair<BigInteger, Int>) =
                outer.second <= inner.second &&
                    outer.first.shiftRight(bits - outer.second) ==
                    inner.first.shiftRight(bits - outer.second)

            val here = start to prefix
            if (ranges.any { covers(it, here) }) return
            if (ranges.none { covers(here, it) }) {
                result += Route(text(start, bits), prefix)
                return
            }
            visit(start, prefix + 1)
            visit(start.setBit(bits - prefix - 1), prefix + 1)
        }
        visit(BigInteger.ZERO, 0)
        return result
    }

    // The addresses here are literals, so this never looks anything up.
    private fun number(address: String) = BigInteger(1, InetAddress.getByName(address).address)

    private fun text(value: BigInteger, bits: Int): String {
        val size = bits / 8
        val raw = value.toByteArray().let { if (it.size > size) it.copyOfRange(1, it.size) else it }
        val bytes = ByteArray(size - raw.size) + raw
        return InetAddress.getByAddress(bytes).hostAddress!!
    }
}
