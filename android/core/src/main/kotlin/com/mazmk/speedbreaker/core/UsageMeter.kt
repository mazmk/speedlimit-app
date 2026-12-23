package com.mazmk.speedbreaker.core

data class Bytes(val down: Long, val up: Long) {
    operator fun plus(other: Bytes) = Bytes(down + other.down, up + other.up)
}

/** Turns the running totals of one engine into the amounts added since the last time they were saved. */
class UsageMeter {
    private var totals = emptyMap<Int, Bytes>()
    private val pending = mutableMapOf<Int, Bytes>()

    /** [now] holds the totals by UID since the engine started. */
    fun update(now: Map<Int, Bytes>) {
        for ((uid, total) in now) {
            val before = totals[uid] ?: Bytes(0, 0)
            val added = Bytes(total.down - before.down, total.up - before.up)
            if (added.down > 0 || added.up > 0) {
                pending[uid] = (pending[uid] ?: Bytes(0, 0)) + added
            }
        }
        totals = totals + now
    }

    fun drain(): Map<Int, Bytes> = pending.toMap().also { pending.clear() }
}
