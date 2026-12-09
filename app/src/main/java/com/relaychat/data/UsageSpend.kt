package com.relaychat.data

import android.content.Context
import com.relaychat.UsageBudgetNotifications
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId

internal data class ModelTokenRates(val input: BigDecimal, val output: BigDecimal) {
    fun estimate(inputTokens: Long, outputTokens: Long): BigDecimal =
        (input * BigDecimal.valueOf(inputTokens) + output * BigDecimal.valueOf(outputTokens)).movePointLeft(6)
}

internal fun usageModelKey(provider: String, model: String): String = "$provider / $model"
internal val RequestActivity.modelKey: String get() = usageModelKey(provider, model)
internal val RequestActivity.hasTextSpend: Boolean
    get() = source == RequestSource.CHAT || source == RequestSource.TITLE || source == RequestSource.SCHEDULED_PROMPT

internal data class SpendEstimate(
    val amount: BigDecimal?,
    val missingRates: Int,
    val missingTokens: Int
)

internal fun estimateSpend(entries: List<RequestActivity>, rates: Map<String, ModelTokenRates>): SpendEstimate {
    var amount: BigDecimal? = null
    var missingRates = 0
    var missingTokens = 0
    for (entry in entries) {
        if (!entry.hasTextSpend) continue
        val price = rates[entry.modelKey]
        val input = entry.inputTokens?.takeIf { it >= 0 }
        val output = entry.outputTokens?.takeIf { it >= 0 }
        if (price == null) missingRates++
        if (input == null || output == null) missingTokens++
        if (price != null && input != null && output != null) {
            amount = (amount ?: BigDecimal.ZERO) + price.estimate(input, output)
        }
    }
    return SpendEstimate(amount, missingRates, missingTokens)
}

private val spendDecimal = Regex("[0-9]{0,9}(?:[.,][0-9]{0,8})?")
internal fun parseSpendDecimal(text: String): BigDecimal? =
    text.trim().takeIf(spendDecimal::matches)?.replace(',', '.')?.toBigDecimalOrNull()

internal data class UsageSpendPreferences(
    val rates: Map<String, ModelTokenRates> = emptyMap(),
    val dailyBudget: BigDecimal? = null
)

internal class UsageSpendStore private constructor(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("usage_spend", Context.MODE_PRIVATE)
    private val mutablePreferences = MutableStateFlow(
        UsageSpendPreferences(
            rates = decodeModelRates(prefs.getString("rates", null)),
            dailyBudget = prefs.getString("dailyBudget", null)?.let(::parseSpendDecimal)?.takeIf { it.signum() > 0 }
        )
    )
    val preferences = mutablePreferences.asStateFlow()

    @Synchronized
    fun setRates(modelKey: String, price: ModelTokenRates?) {
        val current = mutablePreferences.value
        val rates = if (price == null) current.rates - modelKey else current.rates + (modelKey to price)
        prefs.edit().putString("rates", encodeModelRates(rates)).apply()
        mutablePreferences.value = current.copy(rates = rates)
    }

    @Synchronized
    fun setDailyBudget(budget: BigDecimal?) {
        prefs.edit().putString("dailyBudget", budget?.toPlainString()).apply()
        mutablePreferences.value = mutablePreferences.value.copy(dailyBudget = budget)
    }

    @Synchronized
    fun checkBudget(context: Context, entry: RequestActivity, recent: List<RequestActivity>) {
        val current = mutablePreferences.value
        val budget = current.dailyBudget ?: return
        if (!entry.hasTextSpend || entry.modelKey !in current.rates || entry.inputTokens == null || entry.outputTokens == null) return
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        if (prefs.getLong("lastAlertDay", Long.MIN_VALUE) >= today.toEpochDay() || entry.localTime(zone).toLocalDate() != today) return
        val total = estimateSpend(UsageWindow(today, today).filter(recent, zone), current.rates).amount ?: return
        if (total >= budget && UsageBudgetNotifications.post(context)) {
            prefs.edit().putLong("lastAlertDay", today.toEpochDay()).apply()
        }
    }

    companion object {
        @Volatile private var instance: UsageSpendStore? = null
        fun get(context: Context): UsageSpendStore = instance ?: synchronized(this) {
            instance ?: UsageSpendStore(context).also { instance = it }
        }
    }
}

internal fun encodeModelRates(rates: Map<String, ModelTokenRates>): String = JSONObject().apply {
    for ((key, rate) in rates) {
        put(key, JSONObject().put("input", rate.input.toPlainString()).put("output", rate.output.toPlainString()))
    }
}.toString()

internal fun decodeModelRates(json: String?): Map<String, ModelTokenRates> {
    val objectValue = json?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return emptyMap()
    return buildMap {
        for (key in objectValue.keys()) {
            val item = objectValue.optJSONObject(key) ?: continue
            val input = item.string("input")?.let(::parseSpendDecimal) ?: continue
            val output = item.string("output")?.let(::parseSpendDecimal) ?: continue
            put(key, ModelTokenRates(input, output))
        }
    }
}
