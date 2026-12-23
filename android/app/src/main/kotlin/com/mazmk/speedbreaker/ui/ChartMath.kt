package com.mazmk.speedbreaker.ui

import com.mazmk.speedbreaker.core.SpeedUnit
import com.mazmk.speedbreaker.data.HourUsage
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** The smallest of 1, 2, 5, 10, 20, 50, ... that is at least [value]. */
internal fun niceCeiling(value: Long): Long {
    var step = 1L
    while (true) {
        for (factor in longArrayOf(1, 2, 5)) if (step * factor >= value) return step * factor
        step *= 10
    }
}

/** Top of the speed graph in bytes per second, a round number in the unit on display. */
internal fun speedScale(peak: Long, limits: List<Long>, unit: SpeedUnit): Long {
    // A limit belongs in the picture unless it would squash the graph.
    val top = maxOf(peak, limits.filter { it <= peak * 3 }.maxOrNull() ?: 0)
    return when (unit) {
        SpeedUnit.BYTES -> niceCeiling(maxOf(top, 10_000))
        SpeedUnit.BITS -> niceCeiling(maxOf(top * 8, 100_000)) / 8
    }
}

/** One column of the usage chart. */
internal data class Column(val start: LocalDateTime, val down: Long, val up: Long)

/** Every hour of today, including the ones without traffic. */
internal fun hourColumns(usage: List<HourUsage>, today: LocalDate, zone: ZoneId): List<Column> {
    val byHour = usage.groupBy { it.localTime(zone).truncatedTo(ChronoUnit.HOURS) }
    return (0L..23L).map { column(today.atStartOfDay().plusHours(it), byHour) }
}

/** The last [days] days, including the ones without traffic. */
internal fun dayColumns(
    usage: List<HourUsage>,
    today: LocalDate,
    days: Int,
    zone: ZoneId,
): List<Column> {
    val byDay = usage.groupBy { it.localTime(zone).truncatedTo(ChronoUnit.DAYS) }
    return (days - 1L downTo 0L).map { column(today.minusDays(it).atStartOfDay(), byDay) }
}

private fun HourUsage.localTime(zone: ZoneId) =
    LocalDateTime.ofInstant(Instant.ofEpochSecond(hour * 3600), zone)

private fun column(start: LocalDateTime, usage: Map<LocalDateTime, List<HourUsage>>): Column {
    val rows = usage[start].orEmpty()
    return Column(start, rows.sumOf { it.down }, rows.sumOf { it.up })
}
