package com.relaychat.data

import com.relaychat.network.PricingSource
import com.relaychat.network.parseModelPricing
import com.relaychat.network.parseReferenceRate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.json.JSONObject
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
        assertEquals(BigDecimal("0.0075"), estimateSpend(listOf(request.copy(source = RequestSource.COMPACTION)),
            mapOf(request.modelKey to price)).amount?.stripTrailingZeros())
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

    @Test
    fun fetchedReferenceRatesMatchTheProviderAndExactModel() {
        val rates = parseModelPricing(PricingSource.MODELS_DEV, JSONObject("""{
            "openai":{"models":{"example":{"cost":{"input":2.5,"output":10}}}},
            "groq":{"models":{"openai/example":{"cost":{"input":0.1,"output":0.2}}}},
            "google":{"models":{"models/gemini-sample":{"cost":{"input":0.3,"output":2.5}}}},
            "openrouter":{"models":{"openai/example":{"cost":{"input":9,"output":9}}}}
        }"""))

        assertEquals(BigDecimal("0.0075"), estimateSpend(listOf(request), rates).amount?.stripTrailingZeros())
        assertEquals(BigDecimal("0.2"), rates.getValue(usageModelKey("GROQ", "openai/example")).output)
        assertEquals(BigDecimal("0.3"), rates.getValue(usageModelKey("GEMINI", "gemini-sample")).input)
        assertNull(rates[usageModelKey("OPENROUTER", "openai/example")])
        assertNull(rates[usageModelKey("OPENAI", "example-latest")])
        assertNull(estimateSpend(listOf(request.copy(provider = "custom_other")), rates).amount)
    }

    @Test
    fun convertsOpenRouterPerTokenPricesAndRecognizesFreeModels() {
        val rates = parseModelPricing(PricingSource.OPENROUTER, JSONObject("""{
            "data":[
                {"id":"openai/example","pricing":{"prompt":"0.0000025","completion":"0.00001"}},
                {"id":"lab/example:free","pricing":{"prompt":"0","completion":"0"}},
                {"id":"openrouter/auto","pricing":{"prompt":"-1","completion":"-1"}},
                {"id":"lab/unpriced","pricing":{"prompt":"0.000001"}}
            ]
        }"""))

        assertEquals(BigDecimal("2.5"), rates.getValue(usageModelKey("OPENROUTER", "openai/example")).input)
        assertEquals(BigDecimal.ZERO, rates.getValue(usageModelKey("OPENROUTER", "lab/example:free")).output)
        assertEquals(2, rates.size)
    }

    @Test
    fun manualOverridesWinWithoutOverwritingCachedPrices() {
        val automatic = ModelTokenRates(BigDecimal("0.000000000001"), BigDecimal("1.25"))
        val fetched = mapOf(request.modelKey to automatic)
        val cached = decodeModelRates(encodeModelRates(fetched)) { parseReferenceRate(it) }
        val preferences = UsageSpendPreferences(overrides = mapOf(request.modelKey to price),
            catalogs = mapOf(PricingSource.MODELS_DEV to CatalogPrices(cached, 1)))

        assertEquals(fetched, cached)
        assertEquals(price, preferences.rates[request.modelKey])
        assertEquals(automatic, preferences.copy(overrides = emptyMap()).rates[request.modelKey])
    }
}
