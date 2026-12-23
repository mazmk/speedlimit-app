package com.mazmk.speedbreaker.core

/** What the engine enforces for one UID. */
data class UidRule(val blocked: Boolean, val down: Long?, val up: Long?)

/**
 * The configuration as the engine sees it: by UID, because that is all Android can tell us about a
 * connection. Apps that share a UID get the strictest combination of their rules.
 */
data class EngineRules(
    val globalDown: Long?,
    val globalUp: Long?,
    val apps: Map<Int, UidRule>,
) {
    /** Layout expected by jni.cc: global down, global up, then uid, blocked, down, up per app. */
    fun encode(): LongArray {
        val out = LongArray(2 + apps.size * 4)
        out[0] = globalDown ?: 0
        out[1] = globalUp ?: 0
        apps.entries.forEachIndexed { i, (uid, rule) ->
            out[2 + i * 4] = uid.toLong()
            out[3 + i * 4] = if (rule.blocked) 1 else 0
            out[4 + i * 4] = rule.down ?: 0
            out[5 + i * 4] = rule.up ?: 0
        }
        return out
    }

    companion object {
        /** [uidOf] returns null for packages that aren't installed. */
        fun from(config: Config, uidOf: (String) -> Int?): EngineRules {
            val apps = mutableMapOf<Int, UidRule>()
            for ((packageName, rule) in config.apps) {
                if (!rule.isRestricting) continue
                val uid = uidOf(packageName) ?: continue
                val blocked = rule.mode == AppMode.BLOCKED
                val mine = UidRule(
                    blocked,
                    rule.down.takeUnless { blocked },
                    rule.up.takeUnless { blocked },
                )
                val other = apps[uid]
                apps[uid] = if (other == null) mine else UidRule(
                    blocked = mine.blocked || other.blocked,
                    down = lower(mine.down, other.down),
                    up = lower(mine.up, other.up),
                )
            }
            return EngineRules(config.globalDown, config.globalUp, apps)
        }

        private fun lower(a: Long?, b: Long?): Long? =
            if (a == null) b else if (b == null) a else minOf(a, b)
    }
}
