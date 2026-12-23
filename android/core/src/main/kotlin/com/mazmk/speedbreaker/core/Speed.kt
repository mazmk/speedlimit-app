package com.mazmk.speedbreaker.core

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

/** Conversion between bytes per second and what people read and type. 1 KB is 1000 bytes. */
object Speed {
    val PRESETS = listOf(64_000L, 128_000L, 256_000L, 512_000L, 1_000_000L, 2_000_000L, 5_000_000L)

    fun format(bytesPerSecond: Long, unit: SpeedUnit, locale: Locale = Locale.getDefault()): String =
        when (unit) {
            SpeedUnit.BYTES -> scale(bytesPerSecond, listOf("B/s", "KB/s", "MB/s", "GB/s"), locale)
            SpeedUnit.BITS ->
                scale(bytesPerSecond * 8, listOf("bit/s", "kbit/s", "Mbit/s", "Gbit/s"), locale)
        }

    fun formatBytes(bytes: Long, locale: Locale = Locale.getDefault()): String =
        scale(bytes, listOf("B", "KB", "MB", "GB", "TB"), locale)

    /**
     * Reads a custom limit typed in KB/s or kbit/s. Returns null if it isn't a number or is outside
     * the supported range. Both "1.5" and "1,5" are accepted.
     */
    fun parseKilo(text: String, unit: SpeedUnit): Long? {
        val value = text.trim().replace(',', '.').toBigDecimalOrNull() ?: return null
        val bytes = when (unit) {
            SpeedUnit.BYTES -> value * BigDecimal(1000)
            SpeedUnit.BITS -> value * BigDecimal(125)
        }.setScale(0, RoundingMode.HALF_UP)
        if (bytes < BigDecimal(Limits.MIN) || bytes > BigDecimal(Limits.MAX)) return null
        return bytes.toLong()
    }

    /** The text that [parseKilo] reads back as the same limit. */
    fun kiloText(bytesPerSecond: Long, unit: SpeedUnit): String {
        val perKilo = if (unit == SpeedUnit.BYTES) 1000 else 125
        return BigDecimal(bytesPerSecond).divide(BigDecimal(perKilo)).stripTrailingZeros().toPlainString()
    }

    private fun scale(value: Long, units: List<String>, locale: Locale): String {
        var scaled = value.toDouble()
        var index = 0
        while (scaled >= 999.95 && index < units.lastIndex) {
            scaled /= 1000
            index++
        }
        val digits = if (index == 0 || scaled >= 99.95) 0 else 1
        return "%.${digits}f %s".format(locale, scaled, units[index]).replace(Regex("[.,]0 "), " ")
    }
}
