package com.relaychat.ui

import java.math.BigDecimal
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompactNumberTest {
    @Test fun abbreviatesLargeValuesWithAtMostOneDecimal() {
        assertEquals("999", compactNumber(999L, Locale.US))
        assertEquals("1K", compactNumber(1_000L, Locale.US))
        assertEquals("128K", compactNumber(128_000L, Locale.US))
        assertEquals("482.3K", compactNumber(482_315L, Locale.US))
        assertEquals("1.5M", compactNumber(1_500_000L, Locale.US))
        assertEquals("1.2B", compactNumber(1_200_000_000L, Locale.US))
    }

    @Test fun roundsAcrossUnitsAndSupportsSignedLocalizedChartValues() {
        assertEquals("999.9K", compactNumber(999_949L, Locale.US))
        assertEquals("1M", compactNumber(999_950L, Locale.US))
        assertEquals("-1B", compactNumber(-999_950_000L, Locale.US))
        assertEquals("-2,5M", compactNumber(BigDecimal("-2500000.25"), Locale.GERMANY))
        assertEquals("0.025", compactNumber(BigDecimal("0.025"), Locale.US))
    }

    @Test fun exactDisplayStartsAtNinetyFivePercentOfTheLimit() {
        assertFalse(isNearDisplayLimit(30_399, 32_000))
        assertTrue(isNearDisplayLimit(30_400, 32_000))
        assertTrue(isNearDisplayLimit(32_001, 32_000))
        assertTrue(isNearDisplayLimit(0, 0))
    }
}
