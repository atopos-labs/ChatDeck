package com.relaychat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal

class UsageSpendTest {
    private val request = RequestActivity(
        provider = "OPENAI", model = "example", source = RequestSource.CHAT,
        status = RequestStatus.SUCCESS, elapsedMs = 0, inputTokens = 1_000, outputTokens = 500
    )
    private val price = ModelTokenRates(BigDecimal("2.50"), BigDecimal("10.00"))

    @Test
    fun appliesDifferentInputAndOutputPricesToReportedUsageIncludingCancelledRequests() {
        val entries = listOf(request, request.copy(source = RequestSource.SCHEDULED_PROMPT, status = RequestStatus.CANCELLED))

        val estimate = estimateSpend(entries, mapOf(request.modelKey to price))

        assertEquals(BigDecimal("0.015"), estimate.amount?.stripTrailingZeros())
        assertEquals(0, estimate.missingRates)
        assertEquals(0, estimate.missingTokens)
    }

    @Test
    fun distinguishesMissingRatesFromIncompleteUsageAndExcludesNontokenRequests() {
        val entries = listOf(
            request.copy(provider = "custom_other"),
            request.copy(outputTokens = null),
            request.copy(source = RequestSource.IMAGE, model = "image"),
            request.copy(source = RequestSource.TEST, model = "Catalog")
        )
        val rates = mapOf(request.modelKey to price)

        assertEquals(SpendEstimate(null, missingRates = 1, missingTokens = 1), estimateSpend(entries, rates))
        assertEquals(BigDecimal("0.0075"), estimateSpend(entries + request, rates).amount?.stripTrailingZeros())
        val free = ModelTokenRates(BigDecimal.ZERO, BigDecimal.ZERO)
        assertEquals(BigDecimal.ZERO, estimateSpend(listOf(request), mapOf(request.modelKey to free)).amount?.stripTrailingZeros())
    }

    @Test
    fun handlesLargeTokenCountsWithoutRoundingIndividualRequests() {
        val rate = ModelTokenRates(BigDecimal("0.00000001"), BigDecimal.ZERO)

        assertEquals(BigDecimal("0.00000000000001"), rate.estimate(1, 0))
        assertEquals(BigDecimal("92233.72036854775807"), rate.estimate(Long.MAX_VALUE, 0))
    }

    @Test
    fun savesProviderSpecificRatesAndIgnoresInvalidValues() {
        val rates = mapOf(request.modelKey to price, usageModelKey("custom_other", "example") to
            ModelTokenRates(BigDecimal.ZERO, BigDecimal("0.000001")))

        assertEquals(rates, decodeModelRates(encodeModelRates(rates)))
        assertEquals(emptyMap<String, ModelTokenRates>(), decodeModelRates("""{"bad":{"input":"-1","output":"1"}}"""))
        assertEquals(BigDecimal("0.25"), parseSpendDecimal("0,25"))
        assertNull(parseSpendDecimal("NaN"))
        assertNull(parseSpendDecimal("1e4"))
    }
}
