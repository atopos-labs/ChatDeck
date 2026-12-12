package com.relaychat.network

import com.relaychat.data.ModelTokenRates
import com.relaychat.data.ModelSettings
import com.relaychat.data.Provider
import com.relaychat.data.normalizeModelId
import com.relaychat.data.objects
import com.relaychat.data.string
import com.relaychat.data.usageModelKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.math.BigDecimal
import java.util.concurrent.TimeUnit

internal enum class PricingSource(val label: String, val url: String) {
    MODELS_DEV("models.dev", "https://models.dev/api.json"),
    OPENROUTER("OpenRouter", "https://openrouter.ai/api/v1/models"),
    ANONROUTER("AnonRouter", "https://control.anonrouter.ai/v1/catalog/models")
}

internal data class ReferenceModelCatalog(val rates: Map<String, ModelTokenRates>, val contextLimits: Map<String, Int>)

internal object ModelPricing {
    private const val MAX_BYTES = 12L * 1024 * 1024
    private val client = OkHttpClient.Builder().callTimeout(25, TimeUnit.SECONDS).build()

    suspend fun fetch(source: PricingSource): ReferenceModelCatalog = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(source.url).header("Accept", "application/json").build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("${source.label} returned HTTP ${response.code}")
            val body = response.body
            val stream = body.source()
            if (body.contentLength() > MAX_BYTES || stream.request(MAX_BYTES + 1)) {
                throw IOException("Model pricing response is too large")
            }
            parseModelCatalog(source, JSONObject(stream.readUtf8())).takeUnless { it.rates.isEmpty() && it.contextLimits.isEmpty() }
                ?: throw IOException("No model prices or context limits in the catalog")
        }
    }
}

// Map the actual billing provider, never a different host that serves the same model.
private val catalogProviders = mapOf(
    Provider.OPENAI to "openai",
    Provider.ANTHROPIC to "anthropic",
    Provider.GEMINI to "google",
    Provider.VENICE to "venice",
    Provider.NANOGPT to "nano-gpt",
    Provider.CHUTES to "chutes",
    Provider.ANONROUTER to "anonrouter",
    Provider.DEEPSEEK to "deepseek",
    Provider.GROQ to "groq",
    Provider.MISTRAL to "mistral",
    Provider.GROK to "xai",
    Provider.QWEN to "alibaba",
    Provider.KIMI to "moonshotai",
    Provider.SILICONFLOW to "siliconflow",
    Provider.MINIMAX to "minimax",
    Provider.ZAI to "zai",
    Provider.TOGETHER to "togetherai",
    Provider.FIREWORKS to "fireworks-ai",
    Provider.NVIDIA to "nvidia",
    Provider.PERPLEXITY to "perplexity-agent",
    Provider.HUGGING_FACE to "huggingface",
    Provider.CEREBRAS to "cerebras",
    Provider.VERCEL to "vercel",
    Provider.DEEPINFRA to "deepinfra",
    Provider.COHERE to "cohere",
    Provider.POE to "poe",
    Provider.XIAOMI_MIMO to "xiaomi",
    Provider.NOVITA to "novita-ai",
    Provider.SAMBANOVA to "sambanova",
    Provider.AIML to "aimlapi"
)

internal fun parseModelCatalog(source: PricingSource, json: JSONObject): ReferenceModelCatalog {
    val rates = mutableMapOf<String, ModelTokenRates>()
    val limits = mutableMapOf<String, Int>()
    when (source) {
        PricingSource.MODELS_DEV -> for ((provider, catalog) in catalogProviders) {
            val models = json.optJSONObject(catalog)?.optJSONObject("models") ?: continue
            for (id in models.keys()) {
                val model = provider.normalizeModelId(id) ?: continue
                val entry = models.optJSONObject(id) ?: continue
                val key = usageModelKey(provider.name, model)
                entry.optJSONObject("cost")?.let { cost ->
                    cost.rates("input", "output")?.let { base ->
                        val cacheWrite = parseReferenceRate(cost.opt("cache_write"))
                        // Anthropic charges twice its base input rate for one-hour cache writes.
                        val oneHourCacheWrite = base.input.multiply(BigDecimal("2"))
                            .takeIf { provider == Provider.ANTHROPIC && cacheWrite != null }
                        rates[key] = base.copy(cacheRead = parseReferenceRate(cost.opt("cache_read")),
                            cacheWrite = cacheWrite, cacheWriteOneHour = oneHourCacheWrite)
                    }
                }
                entry.optJSONObject("limit")?.contextLimit("context")?.let { limits[key] = it }
            }
        }
        PricingSource.OPENROUTER -> for (item in json.optJSONArray("data").objects()) {
            val model = item.string("id")?.let(Provider.OPENROUTER::normalizeModelId) ?: continue
            val key = usageModelKey(Provider.OPENROUTER.name, model)
            val pricing = item.optJSONObject("pricing")
            pricing?.rates("prompt", "completion", scaleToMillion = 6)?.let { base ->
                rates[key] = base.copy(
                    cacheRead = parseReferenceRate(pricing.opt("input_cache_read"), 6),
                    cacheWrite = parseReferenceRate(pricing.opt("input_cache_write"), 6)
                )
            }
            item.contextLimit("context_length")?.let { limits[key] = it }
        }
        PricingSource.ANONROUTER -> for (item in json.optJSONArray("models").objects()) {
            if (item.string("primaryModality") != "text") continue
            val model = item.string("id")?.let(Provider.ANONROUTER::normalizeModelId) ?: continue
            val key = usageModelKey(Provider.ANONROUTER.name, model)
            item.rates("inputPriceUsdPerMillion", "outputPriceUsdPerMillion")?.let { base ->
                rates[key] = base.copy(
                    cacheRead = parseReferenceRate(item.opt("cacheReadPriceUsdPerMillion")),
                    cacheWrite = parseReferenceRate(item.opt("cacheWritePriceUsdPerMillion"))
                )
            }
            item.contextLimit("contextTokens")?.let { limits[key] = it }
        }
    }
    return ReferenceModelCatalog(rates, limits)
}

internal fun parseContextLimit(value: Any?): Int? = value?.toString()?.toIntOrNull()
    ?.takeIf { it in 1..ModelSettings.MAX_CONTEXT_TOKENS }

private fun JSONObject.contextLimit(key: String): Int? = parseContextLimit(opt(key))

private fun JSONObject.rates(inputKey: String, outputKey: String, scaleToMillion: Int = 0): ModelTokenRates? {
    val input = parseReferenceRate(opt(inputKey), scaleToMillion) ?: return null
    val output = parseReferenceRate(opt(outputKey), scaleToMillion) ?: return null
    return ModelTokenRates(input, output)
}

private val maximumReferenceRate = BigDecimal("1000000000")

internal fun parseReferenceRate(value: Any?, scaleToMillion: Int = 0): BigDecimal? {
    val text = when (value) {
        is String, is Number -> value.toString()
        else -> return null
    }
    return text.takeIf { it.length in 1..40 }?.toBigDecimalOrNull()
        ?.takeIf { it.signum() >= 0 && it.scale() in -9..24 }
        ?.movePointRight(scaleToMillion)?.takeIf { it <= maximumReferenceRate }
}
