package com.relaychat.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class KeyVault internal constructor(context: Context, private val keyStore: () -> KeyStore) {
    constructor(context: Context) : this(context, { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } })

    private val directory = context.noBackupFilesDir

    fun providers(): Set<Provider> = synchronized(lock) {
        Provider.entries.filter { it.keyPage != null && file(keyAlias(it)).baseFile.exists() }.toSet()
    }

    fun read(provider: Provider): String? = synchronized(lock) { read(keyAlias(provider)) }

    fun save(provider: Provider, key: String) = synchronized(lock) { write(keyAlias(provider), key) }

    fun remove(provider: Provider) = synchronized(lock) {
        removeKeyFile(keyAlias(provider))
    }

    internal fun chatGptState(): JSONObject = synchronized(lock) {
        read("relay_chatgpt_accounts")?.let(::JSONObject) ?: JSONObject()
    }

    internal fun saveChatGptState(state: JSONObject) = synchronized(lock) {
        write("relay_chatgpt_accounts", state.toString())
    }

    internal fun mcpServers(): List<McpServer> = synchronized(lock) {
        read(MCP_ALIAS)?.let(::JSONArray)?.objects()?.map(McpServer::fromJson).orEmpty()
    }

    internal fun saveMcpServers(servers: List<McpServer>) = synchronized(lock) {
        if (servers.isEmpty()) removeKeyFile(MCP_ALIAS)
        else write(MCP_ALIAS, JSONArray(servers.map { it.validated().toJson() }).toString())
    }

    internal fun hasTavilyKey(): Boolean = synchronized(lock) { file(TAVILY_ALIAS).baseFile.exists() }

    internal fun readTavilyKey(): String? = synchronized(lock) { read(TAVILY_ALIAS) }

    internal fun saveTavilyKey(key: String?) = synchronized(lock) {
        if (key == null) removeKeyFile(TAVILY_ALIAS) else write(TAVILY_ALIAS, key)
    }

    private fun removeKeyFile(alias: String) {
        val file = file(alias)
        file.delete()
        check(!file.baseFile.exists())
        keyStore().deleteEntry(alias)
    }

    internal fun customIds(): List<String> = synchronized(lock) {
        directory.list().orEmpty().asSequence()
            .filter { it.startsWith(PROFILE_PREFIX) && it.endsWith(".bin") }
            .map { it.removePrefix(PROFILE_PREFIX).removeSuffix(".bin") }
            .filter(::isCustomProviderId).sorted().take(MAX_CUSTOM_PROVIDERS).toList()
    }

    internal fun custom(id: String): CustomProviderRecord? = synchronized(lock) {
        require(isCustomProviderId(id))
        val json = read(PROFILE_PREFIX + id)?.let(::JSONObject) ?: return null
        val provider = CustomProvider.fromJson(json.getJSONObject("provider"))
        require(provider.name == id)
        val headers = json.optString("headers")
        parseHeaders(headers, provider.requiresKey)
        CustomProviderRecord(
            provider, (json.opt("key") as? String)?.takeIf(String::isNotEmpty), headers, json.optString("body"),
            decodeModelSettings(json.optJSONObject("models"))
        )
    }

    internal fun removeCustom(id: String) = synchronized(lock) {
        require(isCustomProviderId(id))
        removeKeyFile(PROFILE_PREFIX + id)
    }

    internal fun saveCustom(record: CustomProviderRecord) = synchronized(lock) {
        val provider = record.provider.validated()
        val alias = PROFILE_PREFIX + provider.name
        require(file(alias).baseFile.exists() || customIds().size < MAX_CUSTOM_PROVIDERS) {
            "You can add up to $MAX_CUSTOM_PROVIDERS custom providers."
        }
        parseHeaders(record.headers, provider.requiresKey)
        val body = requestFields(record.body).takeIf { it.length() > 0 }?.toString().orEmpty()
        write(alias, JSONObject().put("provider", provider.toJson())
            .put("key", record.key).put("headers", record.headers).put("body", body)
            .put("models", encodeModelSettings(record.models)).toString())
    }

    internal fun modelSettings(provider: Provider): Map<String, ModelSettings> = synchronized(lock) {
        decodeModelSettings(read(modelAlias(provider))?.let(::JSONObject))
    }

    internal fun requestOptions(provider: Provider): StoredRequestOptions = synchronized(lock) {
        val json = read(optionsAlias(provider))?.let(::JSONObject)
        StoredRequestOptions(json?.optString("headers").orEmpty(), json?.optString("body").orEmpty())
    }

    internal fun saveRequestOptions(provider: Provider, headers: String, body: String) = synchronized(lock) {
        parseHeaders(headers, provider.requiresKey)
        val fields = requestFields(body)
        write(optionsAlias(provider), JSONObject()
            .put("headers", headers).put("body", if (fields.length() == 0) "" else fields.toString()).toString())
    }

    internal fun saveModelSettings(
        provider: ProviderProfile, modelId: String, settings: ModelSettings?
    ): Map<String, ModelSettings> = synchronized(lock) {
        require(provider.normalizeModelId(modelId) == modelId) { "Enter a valid model ID." }
        val custom = if (provider is CustomProvider) {
            checkNotNull(custom(provider.name)).also { check(it.provider == provider) }
        } else null
        val existing = custom?.models ?: modelSettings(provider as Provider)
        val updated = if (settings == null) existing - modelId else {
            require(modelId in existing || existing.size < MAX_MODEL_OVERRIDES) {
                "You can customize up to $MAX_MODEL_OVERRIDES models per provider."
            }
            existing + (modelId to settings.validated())
        }
        if (custom != null) {
            saveCustom(CustomProviderRecord(custom.provider, custom.key, custom.headers, custom.body, updated))
        } else {
            write(modelAlias(provider as Provider), encodeModelSettings(updated).toString())
        }
        updated
    }

    private fun decodeModelSettings(json: JSONObject?): Map<String, ModelSettings> =
        json?.keys()?.asSequence()?.associateWith { ModelSettings.fromJson(json.getJSONObject(it)) }.orEmpty()

    private fun encodeModelSettings(models: Map<String, ModelSettings>) =
        JSONObject().apply { models.forEach { (id, settings) -> put(id, settings.toJson()) } }

    private fun read(alias: String): String? {
        val bytes = try {
            file(alias).readFully()
        } catch (_: java.io.FileNotFoundException) {
            return null
        }
        require(bytes.size > IV_BYTES && bytes[0] == FORMAT_VERSION)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            keyStore().getKey(alias, null) as SecretKey,
            GCMParameterSpec(128, bytes, 1, IV_BYTES)
        )
        return cipher.doFinal(bytes, IV_BYTES + 1, bytes.size - IV_BYTES - 1).decodeToString()
    }

    private fun write(alias: String, value: String) {
        val store = keyStore()
        val secret = store.getKey(alias, null) as? SecretKey ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply {
                init(
                    KeyGenParameterSpec.Builder(
                        alias,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build()
                )
            }.generateKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secret)
        check(cipher.iv.size == IV_BYTES)
        val bytes = byteArrayOf(FORMAT_VERSION) + cipher.iv + cipher.doFinal(value.encodeToByteArray())
        val file = file(alias)
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (failure: Exception) {
            file.failWrite(stream)
            throw failure
        }
    }

    private fun keyAlias(provider: Provider): String {
        require(provider.keyPage != null)
        return "relay_key_${provider.name.lowercase()}"
    }

    private fun file(alias: String) = AtomicFile(File(directory, "$alias.bin"))
    private fun modelAlias(provider: Provider) = "relay_models_${provider.name.lowercase()}"
    private fun optionsAlias(provider: Provider) = "relay_options_${provider.name.lowercase()}"

    private companion object {
        const val TAVILY_ALIAS = "relay_search_tavily"
        const val MCP_ALIAS = "relay_mcp_servers"
        const val PROFILE_PREFIX = "relay_profile_"
        const val MAX_CUSTOM_PROVIDERS = 24
        const val MAX_MODEL_OVERRIDES = 32
        val lock = Any()
        const val IV_BYTES = 12
        const val FORMAT_VERSION: Byte = 1
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}

internal class StoredRequestOptions(val headers: String, val body: String)

internal class CustomProviderRecord(
    val provider: CustomProvider,
    val key: String? = null,
    val headers: String = "",
    val body: String = "",
    val models: Map<String, ModelSettings> = emptyMap()
)
