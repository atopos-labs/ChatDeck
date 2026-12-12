package com.relaychat.data

import android.content.Context
import android.os.SystemClock
import androidx.core.content.edit
import com.relaychat.UsageBudgetNotifications
import com.relaychat.network.ModelPricing
import com.relaychat.network.PricingSource
import com.relaychat.network.parseReferenceRate
import com.relaychat.network.parseContextLimit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit

internal data class ModelTokenRates(
    val input: BigDecimal,
    val output: BigDecimal,
    val cacheRead: BigDecimal? = null,
    val cacheWrite: BigDecimal? = null,
    val cacheWriteOneHour: BigDecimal? = null
) {
    fun estimate(inputTokens: Long, outputTokens: Long): BigDecimal =
        (input * BigDecimal.valueOf(inputTokens) + output * BigDecimal.valueOf(outputTokens)).movePointLeft(6)
}

internal fun usageModelKey(provider: String, model: String): String = "$provider / $model"
internal val ChatModel.modelKey: String get() = usageModelKey(provider.name, id)
internal val RequestActivity.modelKey: String get() = usageModelKey(provider, model)
internal val RequestActivity.hasTextSpend: Boolean
    get() = source == RequestSource.CHAT || source == RequestSource.TITLE || source == RequestSource.SCHEDULED_PROMPT ||
        source == RequestSource.COMPACTION

internal data class SpendEstimate(
    val amount: BigDecimal?,
    val missingRates: Int,
    val missingTokens: Int
) {
    val partial: Boolean get() = amount != null && (missingRates > 0 || missingTokens > 0)
}

internal fun estimateSpend(entries: List<RequestActivity>, rates: Map<String, ModelTokenRates>): SpendEstimate {
    var amount: BigDecimal? = null
    var missingRates = 0
    var missingTokens = 0
    for (entry in entries) {
        if (!entry.hasTextSpend) continue
        // The router knows the actual route, discounts and tool charges, even for dynamic model IDs.
        if (entry.reportedCostUsd != null) {
            amount = amount.orZero() + entry.reportedCostUsd
            continue
        }
        val price = rates[entry.modelKey]
        val input = entry.inputTokens?.takeIf { it >= 0 }
        val output = entry.outputTokens?.takeIf { it >= 0 }
        val read = entry.cacheReadTokens ?: 0L
        val write = entry.cacheWriteTokens ?: 0L
        val writeOneHour = entry.cacheWriteOneHourTokens ?: 0L
        val writeFiveMinutes = write - writeOneHour
        val incompleteRates = price == null || (read > 0 && price.cacheRead == null) ||
            (writeFiveMinutes > 0 && price.cacheWrite == null) || (writeOneHour > 0 && price.cacheWriteOneHour == null)
        if (incompleteRates) missingRates++
        val emptyUsage = input == 0L && output == 0L && entry.status == RequestStatus.SUCCESS
        if (input == null || output == null || emptyUsage || read !in 0..input ||
            write !in 0..(input - read) || writeOneHour !in 0..write) {
            missingTokens++
            continue
        }
        if (!incompleteRates) {
            val regular = price.estimate(input - read - write, output)
            val cache = (price.cacheRead.orZero() * BigDecimal.valueOf(read) +
                price.cacheWrite.orZero() * BigDecimal.valueOf(writeFiveMinutes) +
                price.cacheWriteOneHour.orZero() * BigDecimal.valueOf(writeOneHour)).movePointLeft(6)
            amount = amount.orZero() + regular + cache
        }
    }
    return SpendEstimate(amount, missingRates, missingTokens)
}

private fun BigDecimal?.orZero(): BigDecimal = this ?: BigDecimal.ZERO

private val spendDecimal = Regex("[0-9]{0,9}(?:[.,][0-9]{0,8})?")
internal fun parseSpendDecimal(text: String): BigDecimal? =
    text.trim().takeIf(spendDecimal::matches)?.replace(',', '.')?.toBigDecimalOrNull()

internal data class UsageSpendPreferences(
    val overrides: Map<String, ModelTokenRates> = emptyMap(),
    val dailyBudget: BigDecimal? = null,
    val catalogs: Map<PricingSource, CatalogPrices> = emptyMap()
) {
    val rates: Map<String, ModelTokenRates> by lazy {
        buildMap {
            // Provider catalogs take priority over models.dev regardless of refresh order.
            PricingSource.entries.forEach { putAll(catalogs[it]?.rates.orEmpty()) }
            for ((key, manual) in overrides) {
                val automatic = get(key)
                put(key, manual.copy(
                    cacheRead = manual.cacheRead ?: automatic?.cacheRead,
                    cacheWrite = manual.cacheWrite ?: automatic?.cacheWrite,
                    cacheWriteOneHour = manual.cacheWriteOneHour ?: automatic?.cacheWriteOneHour
                ))
            }
        }
    }
    val contextLimits: Map<String, Int> by lazy {
        buildMap { PricingSource.entries.forEach { putAll(catalogs[it]?.contextLimits.orEmpty()) } }
    }

    fun sourceFor(modelKey: String): PricingSource? =
        PricingSource.entries.lastOrNull { modelKey in catalogs[it]?.rates.orEmpty() }
}

internal data class CatalogPrices(val rates: Map<String, ModelTokenRates>, val fetchedAt: Long,
    val contextLimits: Map<String, Int> = emptyMap())
internal data class PricingRefresh(val running: Boolean = false, val failed: Set<PricingSource> = emptySet())

internal class UsageSpendStore private constructor(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("usage_spend", Context.MODE_PRIVATE)
    private val mutablePreferences = MutableStateFlow(
        UsageSpendPreferences(
            overrides = decodeModelRates(prefs.getString("rates", null)),
            dailyBudget = prefs.getString("dailyBudget", null)?.let(::parseSpendDecimal)?.takeIf { it.signum() > 0 },
            catalogs = PricingSource.entries.mapNotNull { source ->
                val rates = decodeModelRates(prefs.getString("catalog_${source.name}", null)) { parseReferenceRate(it) }
                val cachedLimits = prefs.getString("context_${source.name}", null)
                val limits = decodeContextLimits(cachedLimits)
                // Refresh the older catalogs while keeping their existing prices available.
                val needsCacheRates = when (source) {
                    PricingSource.MODELS_DEV -> !prefs.getBoolean("catalogCacheRates", false)
                    PricingSource.OPENROUTER -> !prefs.getBoolean("openRouterCacheRates", false)
                    PricingSource.ANONROUTER -> false
                }
                val fetchedAt = if (cachedLimits == null || needsCacheRates) 0 else prefs.getLong("fetched_${source.name}", 0)
                if (rates.isEmpty() && limits.isEmpty()) null else source to CatalogPrices(rates, fetchedAt, limits)
            }.toMap()
        )
    )
    val preferences = mutablePreferences.asStateFlow()
    private val mutableRefresh = MutableStateFlow(PricingRefresh())
    val refresh = mutableRefresh.asStateFlow()
    private val refreshLock = Mutex()
    private val lastAttempt = mutableMapOf<PricingSource, Long>()

    suspend fun refreshPrices(force: Boolean = false, includeAnonRouter: Boolean = false) = withContext(Dispatchers.IO) {
        refreshLock.withLock { refreshCatalogs(force, includeAnonRouter) }
    }

    private suspend fun refreshCatalogs(force: Boolean, includeAnonRouter: Boolean) {
        val now = System.currentTimeMillis()
        val elapsed = SystemClock.elapsedRealtime()
        val cached = mutablePreferences.value.catalogs
        val sources = PricingSource.entries.filter { source ->
            if (source == PricingSource.ANONROUTER && !includeAnonRouter) return@filter false
            force || (cached[source]?.fetchedAt?.let { now - it in 0 until REFRESH_INTERVAL } != true &&
                lastAttempt[source]?.let { elapsed - it < RETRY_INTERVAL } != true)
        }
        if (sources.isEmpty()) return
        mutableRefresh.value = mutableRefresh.value.copy(running = true)
        try {
            val results = coroutineScope {
                sources.map { source ->
                    async {
                        val catalog = try {
                            ModelPricing.fetch(source)
                        } catch (_: IOException) {
                            null
                        } catch (_: JSONException) {
                            null
                        }
                        if (catalog != null) {
                            val rates = catalog.rates.ifEmpty { cached[source]?.rates.orEmpty() }
                            val limits = catalog.contextLimits.ifEmpty { cached[source]?.contextLimits.orEmpty() }
                            saveCatalog(source, CatalogPrices(rates, System.currentTimeMillis(), limits))
                        }
                        source.takeIf { catalog == null }
                    }
                }.awaitAll()
            }
            val attemptedAt = SystemClock.elapsedRealtime()
            for (source in sources) lastAttempt[source] = attemptedAt
            val failed = results.filterNotNull()
            mutableRefresh.value = PricingRefresh(failed = mutableRefresh.value.failed - sources.toSet() + failed)
        } finally {
            mutableRefresh.value = mutableRefresh.value.copy(running = false)
        }
    }

    @Synchronized
    private fun saveCatalog(source: PricingSource, prices: CatalogPrices) {
        prefs.edit {
            putString("catalog_${source.name}", encodeModelRates(prices.rates))
            putString("context_${source.name}", JSONObject(prices.contextLimits).toString())
            putLong("fetched_${source.name}", prices.fetchedAt)
            if (source == PricingSource.MODELS_DEV) putBoolean("catalogCacheRates", true)
            if (source == PricingSource.OPENROUTER) putBoolean("openRouterCacheRates", true)
        }
        val current = mutablePreferences.value
        mutablePreferences.value = current.copy(catalogs = current.catalogs + (source to prices))
    }

    @Synchronized
    fun setRates(modelKey: String, price: ModelTokenRates?) {
        val current = mutablePreferences.value
        val rates = if (price == null) current.overrides - modelKey else current.overrides + (modelKey to price)
        prefs.edit { putString("rates", encodeModelRates(rates)) }
        mutablePreferences.value = current.copy(overrides = rates)
    }

    @Synchronized
    fun setDailyBudget(budget: BigDecimal?) {
        prefs.edit { putString("dailyBudget", budget?.toPlainString()) }
        mutablePreferences.value = mutablePreferences.value.copy(dailyBudget = budget)
    }

    @Synchronized
    fun checkBudget(context: Context, entry: RequestActivity, recent: List<RequestActivity>) {
        val current = mutablePreferences.value
        val budget = current.dailyBudget ?: return
        if (!entry.hasTextSpend) return
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        if (prefs.getLong("lastAlertDay", Long.MIN_VALUE) >= today.toEpochDay() || entry.localTime(zone).toLocalDate() != today) return
        val total = estimateSpend(UsageWindow(today, today).filter(recent, zone), current.rates).amount ?: return
        if (total >= budget && UsageBudgetNotifications.post(context)) {
            prefs.edit { putLong("lastAlertDay", today.toEpochDay()) }
        }
    }

    companion object {
        private val REFRESH_INTERVAL = TimeUnit.DAYS.toMillis(1)
        private val RETRY_INTERVAL = TimeUnit.MINUTES.toMillis(15)
        @Volatile private var instance: UsageSpendStore? = null
        fun get(context: Context): UsageSpendStore = instance ?: synchronized(this) {
            instance ?: UsageSpendStore(context).also { instance = it }
        }
    }
}

internal fun decodeContextLimits(json: String?): Map<String, Int> {
    val entries = json?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return emptyMap()
    return buildMap {
        for (key in entries.keys()) parseContextLimit(entries.opt(key))?.let { put(key, it) }
    }
}

internal fun encodeModelRates(rates: Map<String, ModelTokenRates>): String = JSONObject().apply {
    for ((key, rate) in rates) {
        put(key, JSONObject().put("input", rate.input.toPlainString()).put("output", rate.output.toPlainString())
            .put("cacheRead", rate.cacheRead?.toPlainString()).put("cacheWrite", rate.cacheWrite?.toPlainString())
            .put("cacheWriteOneHour", rate.cacheWriteOneHour?.toPlainString()))
    }
}.toString()

internal fun decodeModelRates(json: String?, parse: (String) -> BigDecimal? = ::parseSpendDecimal): Map<String, ModelTokenRates> {
    val objectValue = json?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return emptyMap()
    return buildMap {
        for (key in objectValue.keys()) {
            val item = objectValue.optJSONObject(key) ?: continue
            val input = item.string("input")?.let(parse) ?: continue
            val output = item.string("output")?.let(parse) ?: continue
            put(key, ModelTokenRates(input, output, item.string("cacheRead")?.let(parse),
                item.string("cacheWrite")?.let(parse), item.string("cacheWriteOneHour")?.let(parse)))
        }
    }
}
