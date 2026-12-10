package com.relaychat

import com.relaychat.data.ChatModel
import com.relaychat.data.ChatProtocol
import com.relaychat.data.CustomProvider
import com.relaychat.data.KeyVault
import com.relaychat.data.ModelSettings
import com.relaychat.data.RequestActivityStore
import com.relaychat.network.ChatApi
import com.relaychat.network.ChatFailure
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.security.KeyStore
import java.util.UUID
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class CustomProviderRemovalTest {
    @Test fun removalErasesCredentialsAndBlocksStaleReferencesEvenWithAnIdenticalProvider() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val store = KeyStore.getInstance("PKCS12").apply { load(null) }
        val vault = KeyVault(context) { store }
        fun config() = ProviderConfiguration(vault, ChatApi(), RequestActivityStore.get(context))
        val providers = config()
        val first = CustomProvider("custom_${UUID.randomUUID()}", "Service", "https://example.com/",
            ChatProtocol.CHAT_COMPLETIONS, "models", "chat/completions")
        val second = first.copy(name = "custom_${UUID.randomUUID()}")
        for (provider in listOf(first, second)) {
            store.setKeyEntry("relay_profile_${provider.name}", KeyGenerator.getInstance("AES").generateKey(), null, null)
            providers.saveCustom(provider, "key-${provider.name}", "X-Tenant: private", "{}")
        }
        val model = ChatModel(first, "model", "Model")
        providers.saveModel(model, ModelSettings(contextTokens = 4096))
        assertNotNull(providers.override(model))

        providers.removeCustom(first)

        assertFalse(store.containsAlias("relay_profile_${first.name}"))
        assertNull(vault.custom(first.name))
        assertEquals(listOf(second.name), vault.customIds())
        assertNull(providers.override(model))
        val reloaded = config().also { it.load() }
        for (current in listOf(providers, reloaded)) {
            assertNull(current.provider(first.name))
            assertEquals(listOf(second), current.configured)
            assertTrue(runCatching { current.connection(first) }.exceptionOrNull() is ChatFailure)
            assertEquals("key-${second.name}", current.connection(second).key)
        }
    }
}
