package com.mazmk.speedbreaker.core

/**
 * Which apps go through the tunnel.
 *
 * Leaving an app out gives it normal, unlimited internet. A blocked or limited app must therefore
 * always be inside, where the engine can refuse or slow its connections.
 */
sealed interface TunnelPlan {
    val includeLocalNetwork: Boolean

    /** Everything except speed-breaker itself. */
    data class AllApps(override val includeLocalNetwork: Boolean) : TunnelPlan

    /** Only these packages. The rest keeps its native speed at no battery cost. */
    data class OnlyApps(
        val packages: Set<String>,
        override val includeLocalNetwork: Boolean,
    ) : TunnelPlan

    companion object {
        /**
         * @param lockdown "Block connections without VPN" is on, so apps outside would lose their
         *   internet.
         */
        fun from(config: Config, lockdown: Boolean, isInstalled: (String) -> Boolean): TunnelPlan {
            val restricted = config.apps.filterValues { it.isRestricting }.keys.filterTo(
                mutableSetOf(),
                isInstalled,
            )
            val everything = lockdown || config.measureAllApps || config.globalDown != null ||
                config.globalUp != null || restricted.isEmpty()
            return if (everything) {
                AllApps(config.includeLocalNetwork)
            } else {
                OnlyApps(restricted, config.includeLocalNetwork)
            }
        }
    }
}
