package com.mazmk.speedbreaker.core

import java.net.InetAddress
import java.util.Locale
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpeedTest {
    private fun bytes(value: Long) = Speed.format(value, SpeedUnit.BYTES, Locale.US)
    private fun bits(value: Long) = Speed.format(value, SpeedUnit.BITS, Locale.US)

    @Test
    fun formatsDecimalUnits() {
        assertEquals("0 B/s", bytes(0))
        assertEquals("999 B/s", bytes(999))
        assertEquals("64 KB/s", bytes(64_000))
        assertEquals("1.5 KB/s", bytes(1_500))
        assertEquals("1 MB/s", bytes(999_999))
        assertEquals("2.5 MB/s", bytes(2_500_000))
        assertEquals("1 GB/s", bytes(1_000_000_000))
    }

    @Test
    fun aByteIsEightBits() {
        assertEquals("512 kbit/s", bits(64_000))
        assertEquals("8 Mbit/s", bits(1_000_000))
    }

    @Test
    fun customLimitsCanBeEditedAgain() {
        for (limit in listOf(8_000L, 12_345L, 333_333L, 7_000_000L, Limits.MAX)) {
            for (unit in SpeedUnit.entries) {
                assertEquals(limit, Speed.parseKilo(Speed.kiloText(limit, unit), unit))
            }
        }
    }

    @Test
    fun parsesCustomLimits() {
        assertEquals(512_000, Speed.parseKilo("512", SpeedUnit.BYTES))
        assertEquals(64_000, Speed.parseKilo("512", SpeedUnit.BITS))
        assertEquals(12_500, Speed.parseKilo(" 12,5 ", SpeedUnit.BYTES))
        for (bad in listOf("", "abc", "0", "-5", "7.9", "99999999999", "1.2.3")) {
            assertNull(Speed.parseKilo(bad, SpeedUnit.BYTES), bad)
        }
    }
}

class ConfigTest {
    @Test
    fun survivesStorage() {
        val config = Config(
            enabled = true,
            globalDown = 512_000,
            apps = mapOf(
                "a" to AppRule(AppMode.LIMITED, 64_000, null),
                "b" to AppRule(AppMode.BLOCKED),
            ),
            unit = SpeedUnit.BITS,
        )
        assertEquals(config, Config.fromJson(config.toJson()))
    }

    @Test
    fun rejectsBadValues() {
        assertFailsWith<IllegalArgumentException> { Config(globalDown = 0) }
        assertFailsWith<IllegalArgumentException> { Config.fromJson("""{"globalUp": 5}""") }
        assertFailsWith<IllegalArgumentException> { Config.fromJson("not json") }
    }

    @Test
    fun rejectsFilesFromANewerVersion() {
        assertFailsWith<IllegalArgumentException> { Config.fromJson("""{"version": 2}""") }
    }

    @Test
    fun toleratesFieldsFromNewerVersions() {
        assertEquals(Config(enabled = true), Config.fromJson("""{"enabled":true,"future":1}"""))
    }
}

class EngineRulesTest {
    private val uids = mapOf("a" to 1, "b" to 2, "sharedA" to 3, "sharedB" to 3)
    private fun rules(config: Config) = EngineRules.from(config) { uids[it] }

    @Test
    fun ignoresNormalAndMissingApps() {
        val rules = rules(
            Config(
                apps = mapOf(
                    "a" to AppRule(AppMode.NORMAL, 64_000, 64_000),
                    "b" to AppRule(AppMode.LIMITED),
                    "gone" to AppRule(AppMode.BLOCKED),
                ),
            ),
        )
        assertTrue(rules.apps.isEmpty())
    }

    @Test
    fun sharedUidGetsTheStrictestRule() {
        val limited = rules(
            Config(
                apps = mapOf(
                    "sharedA" to AppRule(AppMode.LIMITED, 64_000, null),
                    "sharedB" to AppRule(AppMode.LIMITED, 32_000, 16_000),
                ),
            ),
        )
        assertEquals(UidRule(false, 32_000, 16_000), limited.apps[3])
        val blocked = rules(
            Config(
                apps = mapOf(
                    "sharedA" to AppRule(AppMode.BLOCKED),
                    "sharedB" to AppRule(AppMode.LIMITED, 32_000, 16_000),
                ),
            ),
        )
        assertTrue(blocked.apps.getValue(3).blocked)
    }

    @Test
    fun encodesUnlimitedAsZero() {
        val config = Config(globalUp = 8_000, apps = mapOf("b" to AppRule(AppMode.LIMITED, 9_000)))
        assertContentEquals(longArrayOf(0, 8_000, 2, 0, 9_000, 0), rules(config).encode())
    }
}

class TunnelPlanTest {
    @Test
    fun usesOnlyRestrictedAppsWhenThereIsNoGlobalLimit() {
        val config = Config(
            apps = mapOf(
                "a" to AppRule(AppMode.BLOCKED),
                "b" to AppRule(AppMode.LIMITED, 64_000),
                "c" to AppRule(AppMode.NORMAL, 64_000),
            ),
        )
        assertEquals(
            TunnelPlan.OnlyApps(setOf("a", "b"), false),
            TunnelPlan.from(config, lockdown = false) { true },
        )
        assertIs<TunnelPlan.AllApps>(TunnelPlan.from(config, lockdown = true) { true })
        assertIs<TunnelPlan.AllApps>(
            TunnelPlan.from(config.copy(measureAllApps = true), lockdown = false) { true },
        )
        assertIs<TunnelPlan.AllApps>(
            TunnelPlan.from(config.copy(globalUp = 64_000), lockdown = false) { true },
        )
    }

    /** The rule that keeps blocking honest: a restricted app is never left out of the tunnel. */
    @Test
    fun restrictedAppsAreAlwaysInside() {
        val random = Random(1)
        fun limit() = if (random.nextBoolean()) null else 64_000L
        repeat(20_000) {
            val apps = (0..random.nextInt(4)).associate {
                "app$it" to AppRule(AppMode.entries.random(random), limit(), limit())
            }
            val config = Config(Config.VERSION, true, limit(), limit(), apps)
            val installed = apps.keys.filter { random.nextInt(4) > 0 }.toSet()
            when (val plan = TunnelPlan.from(config, random.nextBoolean()) { it in installed }) {
                is TunnelPlan.AllApps -> Unit
                is TunnelPlan.OnlyApps -> {
                    val restricted = apps.filter { it.value.isRestricting }.keys intersect installed
                    assertEquals(restricted, plan.packages)
                    // An empty list would mean "every app" to Android.
                    assertTrue(plan.packages.isNotEmpty())
                }
            }
        }
    }
}

class UsageMeterTest {
    @Test
    fun countsEveryByteOnce() {
        val meter = UsageMeter()
        meter.update(mapOf(1 to Bytes(100, 10)))
        meter.update(mapOf(1 to Bytes(150, 10), 2 to Bytes(0, 5)))
        assertEquals(mapOf(1 to Bytes(150, 10), 2 to Bytes(0, 5)), meter.drain())
        meter.update(mapOf(1 to Bytes(150, 10), 2 to Bytes(0, 7)))
        assertEquals(mapOf(2 to Bytes(0, 2)), meter.drain())
        assertTrue(meter.drain().isEmpty())
    }
}

class RoutesTest {
    private fun covered(routes: List<Route>, address: String): Boolean {
        val target = InetAddress.getByName(address).address
        return routes.any { route ->
            val base = InetAddress.getByName(route.address).address
            base.size == target.size && (0 until route.prefix).all { bit ->
                val mask = 0x80 shr (bit % 8)
                (base[bit / 8].toInt() and mask) == (target[bit / 8].toInt() and mask)
            }
        }
    }

    @Test
    fun leavesTheLocalNetworkOut() {
        val v4 = Routes.ipv4(includeLocalNetwork = false)
        for (inside in listOf("8.8.8.8", "1.1.1.1", "172.32.0.1", "192.167.1.1", "100.64.0.1")) {
            assertTrue(covered(v4, inside), inside)
        }
        for (outside in listOf("192.168.1.10", "10.0.2.2", "172.20.1.1", "224.0.0.251", "127.0.0.1")) {
            assertFalse(covered(v4, outside), outside)
        }
        val v6 = Routes.ipv6(includeLocalNetwork = false)
        // The second one carries IPv4 on IPv6-only mobile networks.
        for (inside in listOf("2606:4700::1111", "64:ff9b::808:808")) assertTrue(covered(v6, inside))
        for (outside in listOf("fd00::1", "fe80::1", "ff02::fb")) assertFalse(covered(v6, outside))
    }

    @Test
    fun canIncludeTheLocalNetwork() {
        assertTrue(covered(Routes.ipv4(includeLocalNetwork = true), "192.168.1.10"))
        assertFalse(covered(Routes.ipv4(includeLocalNetwork = true), "224.0.0.251"))
        assertTrue(covered(Routes.ipv6(includeLocalNetwork = true), "fd00::1"))
    }
}
