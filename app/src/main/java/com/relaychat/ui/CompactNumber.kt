package com.relaychat.ui

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Locale

private val compactSuffixes = listOf("", "K", "M", "B", "T")
private val thousand = BigDecimal.valueOf(1_000)

internal fun compactNumber(value: Int): String = compactNumber(value.toLong())

internal fun compactNumber(value: Long, locale: Locale = Locale.getDefault()): String =
    compactNumber(BigDecimal.valueOf(value), locale)

internal fun compactNumber(value: BigDecimal, locale: Locale = Locale.getDefault()): String {
    val format = NumberFormat.getNumberInstance(locale)
    if (value.abs() < thousand) {
        format.maximumFractionDigits = value.stripTrailingZeros().scale().coerceAtLeast(0)
        return format.format(value)
    }

    var scaled = value
    var unit = 0
    while (unit < compactSuffixes.lastIndex && scaled.abs() >= thousand) {
        scaled = scaled.movePointLeft(3)
        unit++
    }
    var rounded = scaled.setScale(1, RoundingMode.HALF_UP)
    if (rounded.abs() >= thousand && unit < compactSuffixes.lastIndex) {
        rounded = scaled.movePointLeft(3).setScale(1, RoundingMode.HALF_UP)
        unit++
    }
    format.maximumFractionDigits = 1
    return format.format(rounded) + compactSuffixes[unit]
}

// Keep the last five percent visible precisely so rounding cannot hide the remaining space.
internal fun isNearDisplayLimit(count: Long, limit: Int): Boolean = count >= limit.toLong() - limit / 20
