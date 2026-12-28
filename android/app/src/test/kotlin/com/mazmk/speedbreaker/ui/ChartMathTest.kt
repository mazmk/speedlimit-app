package com.mazmk.speedbreaker.ui

import com.mazmk.speedbreaker.core.SpeedUnit
import com.mazmk.speedbreaker.data.HourUsage
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals

class ChartMathTest {
    private val zone = ZoneId.of("Asia/Karachi")  // UTC+5
    private val today = LocalDate.of(2026, 12, 23)
    private fun hour(time: LocalDateTime) = time.atZone(zone).toEpochSecond() / 3600

    @Test
    fun scalesAreRoundNumbers() {
        assertEquals(listOf(1L, 2L, 5L, 10L, 200L), listOf(0L, 2L, 3L, 6L, 101L).map(::niceCeiling))
        assertEquals(10_000, speedScale(0, emptyList(), SpeedUnit.BYTES))
        assertEquals(1_000_000, speedScale(520_000, listOf(512_000), SpeedUnit.BYTES))
        assertEquals(5_000_000 / 8, speedScale(512_000, emptyList(), SpeedUnit.BITS))
        // Shows a limit that is near, and leaves out one that would squash the graph.
        assertEquals(500_000, speedScale(200_000, listOf(500_000), SpeedUnit.BYTES))
        assertEquals(200_000, speedScale(200_000, listOf(5_000_000), SpeedUnit.BYTES))
    }

    @Test
    fun hoursAreInLocalTime() {
        val usage = listOf(
            HourUsage(hour(today.atTime(0, 0)), 5, 1),
            HourUsage(hour(today.atTime(23, 0)), 7, 2),
        )
        val columns = hourColumns(usage, today, zone)
        assertEquals(24, columns.size)
        assertEquals(Column(today.atStartOfDay(), 5, 1), columns.first())
        assertEquals(Column(today.atTime(23, 0), 7, 2), columns.last())
        assertEquals(12, columns.sumOf { it.down })
    }

    @Test
    fun daysAddUpTheirHours() {
        val usage = listOf(
            HourUsage(hour(today.minusDays(6).atTime(3, 0)), 1, 0),
            HourUsage(hour(today.atTime(1, 0)), 10, 1),
            HourUsage(hour(today.atTime(2, 0)), 20, 2),
        )
        val columns = dayColumns(usage, today, 7, zone)
        assertEquals(listOf(1L, 0, 0, 0, 0, 0, 30), columns.map { it.down })
        assertEquals(3, columns.last().up)
    }

    @Test
    fun gaugeIsFullAtTheLimit() {
        assertEquals(0.5f, gaugeLevel(256_000, 512_000, peak = 256_000, SpeedUnit.BYTES))
        assertEquals(1f, gaugeLevel(600_000, 512_000, peak = 600_000, SpeedUnit.BYTES))
    }

    @Test
    fun gaugeWithoutALimitFollowsTheRecentPeak() {
        assertEquals(0.4f, gaugeLevel(200_000, null, peak = 400_000, SpeedUnit.BYTES))
        assertEquals(0f, gaugeLevel(0, null, peak = 0, SpeedUnit.BYTES))
    }
}
