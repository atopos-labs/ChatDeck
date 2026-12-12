package com.relaychat.data

import com.relaychat.network.PricingSource
import com.relaychat.network.parseModelCatalog
import com.relaychat.network.parseReferenceRate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    fun officialAnonRouterPricesWinRegardlessOfDownloadOrderAndIgnoreUnpricedMedia() {
        val catalog = parseModelCatalog(PricingSource.ANONROUTER, JSONObject("""{"models":[
            {"id":"~lab/chat-latest","primaryModality":"text","contextTokens":64000,
             "inputPriceUsdPerMillion":0.23,"outputPriceUsdPerMillion":1.06,"cacheReadPriceUsdPerMillion":0.06},
            {"id":"lab/free:free","primaryModality":"text","inputPriceUsdPerMillion":0,"outputPriceUsdPerMillion":0},
            {"id":"lab/unavailable","primaryModality":"text","inputPriceUsdPerMillion":null,"outputPriceUsdPerMillion":null},
            {"id":"lab/image","primaryModality":"image","inputPriceUsdPerMillion":1,"outputPriceUsdPerMillion":1}
        ]}"""))
        val entry = request.copy(provider = "ANONROUTER", model = "~lab/chat-latest")
        val prefs = UsageSpendPreferences(catalogs = mapOf(
            PricingSource.ANONROUTER to CatalogPrices(catalog.rates, 1, catalog.contextLimits),
            PricingSource.MODELS_DEV to CatalogPrices(mapOf(entry.modelKey to price), 2)))
        assertEquals(2, catalog.rates.size)
        assertEquals(PricingSource.ANONROUTER, prefs.sourceFor(entry.modelKey))
        assertEquals(64_000, prefs.contextLimits[entry.modelKey])
        assertEquals(BigDecimal("0.00076"), estimateSpend(listOf(entry), prefs.rates).amount?.stripTrailingZeros())
        assertEquals(BigDecimal.ZERO, estimateSpend(listOf(entry.copy(model = "lab/free:free")), prefs.rates).amount?.stripTrailingZeros())
        assertEquals(price.copy(cacheRead = BigDecimal("0.06")),
            prefs.copy(overrides = mapOf(entry.modelKey to price)).rates[entry.modelKey])
    }

    @Test
    fun anonRouterVariantUsesItsOwnPriceAndMissingVariantsStayUnpriced() {
        val catalog = parseModelCatalog(PricingSource.ANONROUTER, JSONObject("""{"models":[
            {"id":"deepseek/deepseek-v4.1-flash","primaryModality":"text",
             "inputPriceUsdPerMillion":0.72,"outputPriceUsdPerMillion":1.75},
            {"id":"deepseek/deepseek-v4.1-flash-1017-uncensored","primaryModality":"text",
             "inputPriceUsdPerMillion":0.38,"outputPriceUsdPerMillion":1.52}
        ]}"""))
        val entry = request.copy(provider = "ANONROUTER", model = "deepseek/deepseek-v4.1-flash-1017-uncensored")
        val exact = estimateSpend(listOf(entry), catalog.rates)
        assertEquals(BigDecimal("0.00114"), exact.amount?.stripTrailingZeros())
        val missing = entry.copy(model = "deepseek/deepseek-v4.1-flash-unknown")
        assertEquals(SpendEstimate(null, 1, 0), estimateSpend(listOf(missing), catalog.rates))
    }

    @Test
    fun reportedChargesAreIndependentOfRatesAndMissingUsageIsNeverSilentlyFree() {
        val charge = request.copy(reportedCostUsd = BigDecimal("0.003"), inputTokens = null, outputTokens = null)
        val rates = mapOf(request.modelKey to price)
        assertEquals(SpendEstimate(BigDecimal("0.003"), 0, 0), estimateSpend(listOf(charge), emptyMap()))
        assertEquals(BigDecimal("0.0105"), estimateSpend(listOf(charge, request), rates).amount?.stripTrailingZeros())
        val empty = request.copy(inputTokens = 0, outputTokens = 0)
        assertEquals(SpendEstimate(null, 0, 1), estimateSpend(listOf(empty), rates))
        assertTrue(estimateSpend(listOf(charge.copy(reportedCostUsd = BigDecimal.ZERO), empty), rates).partial)
        val first = ReplyUsage(5, 3, reportedCostUsd = BigDecimal("0.002"))
        assertEquals(BigDecimal("0.004"), first.addAttempt(first).reportedCostUsd)
        assertNull(first.addAttempt(ReplyUsage(3, 2)).reportedCostUsd)
        assertEquals(first, first.updatedWith(first))
    }

    @Test
    fun cachedInputCountsSurviveAllProtocolsAndUseDiscountedPrices() {
        val pricing = parseModelCatalog(PricingSource.OPENROUTER, JSONObject("""{"data":[
            {"id":"test","pricing":{"prompt":"0.000002","completion":"0.00001",
                "input_cache_read":"0.0000002","input_cache_write":"0.0000025"}}
        ]}""")).rates.getValue("OPENROUTER / test")
        for (protocol in ChatProtocol.entries) {
            val entry = request.withTokenUsage(ReplyUsage(1000, 500, cachedTokens = 800, cacheWriteTokens = 100), protocol)
            assertEquals(BigDecimal("0.00561"), estimateSpend(listOf(entry), mapOf(entry.modelKey to pricing))
                .amount?.stripTrailingZeros())
        }
    }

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
    fun pricesAnthropicCacheReadsAndWriteDurationsSeparatelyAndRequiresTheirRates() {
        val entry = request.withTokenUsage(ReplyUsage(29, 9, cachedTokens = 4,
            cacheWriteTokens = 10, cacheWriteOneHourTokens = 3), ChatProtocol.MESSAGES)
        val prices = ModelTokenRates(BigDecimal("2"), BigDecimal("10"), BigDecimal("0.2"), BigDecimal("2.5"), BigDecimal("4"))

        assertEquals(29L, requestUsage(listOf(entry)).inputTokens)
        assertEquals(SpendEstimate(BigDecimal("0.0001503"), 0, 0),
            estimateSpend(listOf(entry), mapOf(entry.modelKey to prices)).let { it.copy(amount = it.amount?.stripTrailingZeros()) })
        assertEquals(SpendEstimate(null, 1, 0), estimateSpend(listOf(entry), mapOf(entry.modelKey to prices.copy(cacheWriteOneHour = null))))
        assertEquals(mapOf(entry.modelKey to prices), decodeModelRates(encodeModelRates(mapOf(entry.modelKey to prices))))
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
        val rates = parseModelCatalog(PricingSource.MODELS_DEV, JSONObject("""{
            "openai":{"models":{"example":{"cost":{"input":2.5,"output":10}}}},
            "groq":{"models":{"openai/example":{"cost":{"input":0.1,"output":0.2}}}},
            "anthropic":{"models":{"claude":{"cost":{"input":3,"output":15,"cache_read":0.3,"cache_write":3.75}}}},
            "google":{"models":{"models/gemini-sample":{"cost":{"input":0.3,"output":2.5}}}},
            "openrouter":{"models":{"openai/example":{"cost":{"input":9,"output":9}}}}
        }""")).rates

        assertEquals(BigDecimal("0.0075"), estimateSpend(listOf(request), rates).amount?.stripTrailingZeros())
        assertEquals(BigDecimal("0.2"), rates.getValue(usageModelKey("GROQ", "openai/example")).output)
        assertEquals(BigDecimal("0.3"), rates.getValue(usageModelKey("GEMINI", "gemini-sample")).input)
        val claude = rates.getValue(usageModelKey("ANTHROPIC", "claude"))
        assertEquals(BigDecimal("0.3"), claude.cacheRead)
        assertEquals(BigDecimal("3.75"), claude.cacheWrite)
        assertEquals(BigDecimal("6"), claude.cacheWriteOneHour)
        assertNull(rates[usageModelKey("OPENROUTER", "openai/example")])
        assertNull(rates[usageModelKey("OPENAI", "example-latest")])
        assertNull(estimateSpend(listOf(request.copy(provider = "custom_other")), rates).amount)
    }

    @Test
    fun convertsOpenRouterPerTokenPricesAndRecognizesFreeModels() {
        val rates = parseModelCatalog(PricingSource.OPENROUTER, JSONObject("""{
            "data":[
                {"id":"openai/example","pricing":{"prompt":"0.0000025","completion":"0.00001"}},
                {"id":"lab/example:free","pricing":{"prompt":"0","completion":"0"}},
                {"id":"openrouter/auto","pricing":{"prompt":"-1","completion":"-1"}},
                {"id":"lab/unpriced","pricing":{"prompt":"0.000001"}}
            ]
        }""")).rates

        assertEquals(BigDecimal("2.5"), rates.getValue(usageModelKey("OPENROUTER", "openai/example")).input)
        assertEquals(BigDecimal.ZERO, rates.getValue(usageModelKey("OPENROUTER", "lab/example:free")).output)
        assertEquals(2, rates.size)
    }

    @Test
    fun cachesProviderSpecificContextLimitsEvenForModelsWithoutPrices() {
        val modelsDev = parseModelCatalog(PricingSource.MODELS_DEV, JSONObject("""{
            "openai":{"models":{"example":{"limit":{"context":128000}},"broken":{"limit":{"context":0}}}},
            "google":{"models":{"models/example":{"limit":{"context":32000}}}}
        }"""))
        val openRouter = parseModelCatalog(PricingSource.OPENROUTER, JSONObject("""{
            "data":[{"id":"lab/example","context_length":64000},{"id":"lab/broken","context_length":-1}]
        }"""))
        val catalogs = mapOf(
            PricingSource.MODELS_DEV to CatalogPrices(modelsDev.rates, 1, modelsDev.contextLimits),
            PricingSource.OPENROUTER to CatalogPrices(openRouter.rates, 1, openRouter.contextLimits)
        )
        val limits = UsageSpendPreferences(catalogs = catalogs).contextLimits

        assertEquals(mapOf("OPENAI / example" to 128_000, "GEMINI / example" to 32_000, "OPENROUTER / lab/example" to 64_000), limits)
        assertEquals(limits, decodeContextLimits(JSONObject(limits).toString()))
        assertEquals(emptyMap<String, Int>(), decodeContextLimits(null))
        assertTrue(modelsDev.rates.isEmpty())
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
