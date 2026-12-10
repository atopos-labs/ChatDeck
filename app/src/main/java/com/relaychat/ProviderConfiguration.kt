package com.relaychat

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.relaychat.data.ChatModel
import com.relaychat.data.CustomProvider
import com.relaychat.data.CustomProviderRecord
import com.relaychat.data.KeyVault
import com.relaychat.data.ModelSettings
import com.relaychat.data.Provider
import com.relaychat.data.ProviderProfile
import com.relaychat.data.RequestActivity
import com.relaychat.data.RequestFailure
import com.relaychat.data.RequestActivityStore
import com.relaychat.data.RequestSource
import com.relaychat.data.RequestStatus
import com.relaychat.data.StoredRequestOptions
import com.relaychat.data.withModelSettings
import com.relaychat.data.parseHeaders
import com.relaychat.data.requestFields
import com.relaychat.network.ChatApi
import com.relaychat.network.ChatFailure
import com.relaychat.network.ChatRequestOptions
import com.relaychat.network.ConnectionTestResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal class ProviderConfiguration(
    private val vault: KeyVault,
    private val api: ChatApi,
    private val requestActivity: RequestActivityStore
) {
    val chatGpt = ChatGptSessions(vault)

    var customProviders by mutableStateOf(emptyList<CustomProvider>())
        private set
    private var customWithKeys by mutableStateOf(emptySet<String>())
    private var modelSettings by mutableStateOf(emptyMap<String, Map<String, ModelSettings>>())

    val configured: List<CustomProvider>
        get() = customProviders.filter { it.enabled && (!it.requiresKey || it.name in customWithKeys) }

    suspend fun load(): Boolean {
        var unreadable = false
        val (custom, settings) = withContext(Dispatchers.IO) {
            val profiles = vault.customIds().mapNotNull { id ->
                runCatching { vault.custom(id) }.getOrElse { unreadable = true; null }
            }
            val builtIn = Provider.entries.filter { it.baseUrl != null }.associate { provider ->
                val overrides = runCatching { vault.modelSettings(provider) }.getOrElse {
                    unreadable = true
                    emptyMap()
                }
                provider.name to overrides
            }
            profiles to (builtIn + profiles.associate { it.provider.name to it.models })
        }
        customProviders = custom.map { it.provider }.sortedBy { it.label.lowercase() }
        customWithKeys = custom.filter { it.key != null }.map { it.provider.name }.toSet()
        modelSettings = settings
        return !unreadable
    }

    fun provider(name: String): ProviderProfile? =
        Provider.entries.firstOrNull { it.name == name && it.baseUrl != null }
            ?: customProviders.firstOrNull { it.name == name }

    fun override(model: ChatModel): ModelSettings? = modelSettings[model.provider.name]?.get(model.id)

    fun configuredCustomModels(): List<ChatModel> = configured.flatMap { provider ->
        modelSettings[provider.name].orEmpty().map { (id, settings) -> ChatModel(provider, id, id, settings) }
    }

    fun resolveModel(model: ChatModel): ChatModel {
        val provider = provider(model.provider.name) ?: model.provider
        return model.copy(provider = provider).withModelSettings(override(model))
    }

    suspend fun editFields(provider: CustomProvider): ProviderEditFields = withContext(Dispatchers.IO) {
        val record = checkNotNull(vault.custom(provider.name))
        ProviderEditFields(record.key != null, record.headers, record.body)
    }

    suspend fun saveCustom(provider: CustomProvider, key: String, headers: String, body: String) {
        val record = withContext(Dispatchers.IO) {
            customDraft(provider, key, headers, body).also(vault::saveCustom)
        }
        customProviders = (customProviders.filterNot { it.name == provider.name } + record.provider)
            .sortedBy { it.label.lowercase() }
        customWithKeys = if (record.key == null) customWithKeys - provider.name else customWithKeys + provider.name
        modelSettings = modelSettings + (provider.name to record.models)
    }

    suspend fun removeCustom(provider: CustomProvider) {
        withContext(Dispatchers.IO) { vault.removeCustom(provider.name) }
        customProviders = customProviders.filterNot { it.name == provider.name }
        customWithKeys = customWithKeys - provider.name
        modelSettings = modelSettings - provider.name
    }

    suspend fun testCustom(provider: CustomProvider, key: String, headers: String, body: String): ConnectionTestResult {
        val record = withContext(Dispatchers.IO) { customDraft(provider, key, headers, body) }
        return checkConnection(record.provider, record.key, requestOptions(record))
    }

    suspend fun testBuiltIn(provider: Provider, input: String): ConnectionTestResult {
        val key = input.trim()
        require(key.length <= 4096 && key.all { it in '!'..'~' }) { "Enter a valid API key without spaces." }
        val credentials = if (key.isEmpty()) connection(provider) else ProviderConnection(key, builtInOptions(provider))
        return checkConnection(provider, credentials.key, credentials.options)
    }

    private suspend fun checkConnection(
        provider: ProviderProfile, key: String?, options: ChatRequestOptions?
    ): ConnectionTestResult {
        val started = SystemClock.elapsedRealtime()
        var status = RequestStatus.ERROR
        var failureCategory: RequestFailure? = null
        try {
            val result = api.testConnection(provider, key, options)
            status = RequestStatus.SUCCESS
            return result
        } catch (cancelled: CancellationException) {
            status = RequestStatus.CANCELLED
            throw cancelled
        } catch (failure: Exception) {
            failureCategory = RequestFailure.from(failure)
            throw failure
        } finally {
            val activity = RequestActivity(provider = provider.name, model = "Catalog", source = RequestSource.TEST,
                status = status, elapsedMs = SystemClock.elapsedRealtime() - started, failure = failureCategory)
            withContext(NonCancellable + Dispatchers.IO) { runCatching { requestActivity.record(activity) } }
        }
    }

    suspend fun editBuiltInOptions(provider: Provider): StoredRequestOptions =
        withContext(Dispatchers.IO) { vault.requestOptions(provider) }

    suspend fun saveBuiltInOptions(provider: Provider, headers: String, body: String) =
        withContext(Dispatchers.IO) { vault.saveRequestOptions(provider, headers, body) }

    suspend fun builtInOptions(provider: Provider): ChatRequestOptions =
        withContext(Dispatchers.IO) { builtInRequestOptions(provider) }

    suspend fun saveModel(model: ChatModel, settings: ModelSettings?) {
        val provider = checkNotNull(provider(model.provider.name))
        val saved = withContext(Dispatchers.IO) { vault.saveModelSettings(provider, model.id, settings) }
        modelSettings = modelSettings + (provider.name to saved)
    }

    suspend fun connection(provider: ProviderProfile): ProviderConnection {
        try {
            return withContext(Dispatchers.IO) {
                if (provider == Provider.CHATGPT) return@withContext ProviderConnection(chatGpt.accessToken())
                when (provider) {
                    is Provider -> ProviderConnection(
                        vault.read(provider) ?: throw ChatFailure("Add your ${provider.label} API key in Settings, then retry."),
                        builtInRequestOptions(provider)
                    )
                    is CustomProvider -> {
                        val record = vault.custom(provider.name)
                        if (record == null || record.provider != provider || !record.provider.enabled) {
                            throw ChatFailure("${provider.label}’s settings changed. Check Settings, then retry.")
                        }
                        ProviderConnection(record.key, requestOptions(record))
                    }
                }
            }
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: ChatFailure) {
            throw failure
        } catch (_: Exception) {
            throw ChatFailure("Android couldn’t unlock ${provider.label}’s credentials. Check Settings.")
        }
    }

    private fun customDraft(provider: CustomProvider, key: String, headers: String, body: String): CustomProviderRecord {
        val validated = provider.validated()
        val old = vault.custom(provider.name)
        val sameScope = old?.provider?.credentialScope() == validated.credentialScope()
        parseHeaders(headers, validated.requiresKey)
        requestFields(body)
        val effectiveKey = if (validated.requiresKey) {
            val entered = key.trim().takeIf(String::isNotEmpty)
            val candidate = entered ?: old?.key?.takeIf { sameScope }
            require(candidate != null && candidate.length <= 4096 && candidate.all { it in '!'..'~' }) {
                "Enter a valid API key without spaces."
            }
            candidate
        } else null
        return CustomProviderRecord(
            validated, effectiveKey, headers, body,
            if (sameScope) old?.models.orEmpty() else emptyMap()
        )
    }

    private fun requestOptions(record: CustomProviderRecord) =
        ChatRequestOptions(parseHeaders(record.headers, record.provider.requiresKey), record.body)

    private fun builtInRequestOptions(provider: Provider): ChatRequestOptions {
        val stored = vault.requestOptions(provider)
        return ChatRequestOptions(parseHeaders(stored.headers, provider.requiresKey), stored.body)
    }
}

internal class ProviderConnection(val key: String?, val options: ChatRequestOptions? = null)
internal class ProviderEditFields(val hasKey: Boolean, val headers: String, val body: String)
