package com.relaychat.network

import com.relaychat.data.ModelTokenRates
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
    OPENROUTER("OpenRouter", "https://openrouter.ai/api/v1/models")
}

internal object ModelPricing {
    private const val MAX_BYTES = 12L * 1024 * 1024
    private val client = OkHttpClient.Builder().callTimeout(12, TimeUnit.SECONDS).build()

    suspend fun fetch(source: PricingSource): Map<String, ModelTokenRates> = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(source.url).header("Accept", "application/json").build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("${source.label} returned HTTP ${response.code}")
            val body = response.body ?: throw IOException("Empty model pricing response")
            val stream = body.source()
            if (body.contentLength() > MAX_BYTES || stream.request(MAX_BYTES + 1)) {
                throw IOException("Model pricing response is too large")
            }
            parseModelPricing(source, JSONObject(stream.readUtf8())).takeUnless { it.isEmpty() }
                ?: throw IOException("No model prices in the catalog")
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

internal fun parseModelPricing(source: PricingSource, json: JSONObject): Map<String, ModelTokenRates> = buildMap {
    when (source) {
        PricingSource.MODELS_DEV -> for ((provider, catalog) in catalogProviders) {
            val models = json.optJSONObject(catalog)?.optJSONObject("models") ?: continue
            for (id in models.keys()) {
                val model = provider.normalizeModelId(id) ?: continue
                val cost = models.optJSONObject(id)?.optJSONObject("cost") ?: continue
                val rates = cost.rates("input", "output") ?: continue
                put(usageModelKey(provider.name, model), rates)
            }
        }
        PricingSource.OPENROUTER -> for (item in json.optJSONArray("data").objects()) {
            val model = item.string("id")?.let(Provider.OPENROUTER::normalizeModelId) ?: continue
            val price = item.optJSONObject("pricing")?.rates("prompt", "completion", scaleToMillion = 6) ?: continue
            put(usageModelKey(Provider.OPENROUTER.name, model), price)
        }
    }
}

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
