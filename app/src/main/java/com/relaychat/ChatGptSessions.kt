package com.relaychat

import com.relaychat.data.KeyVault
import com.relaychat.network.ChatFailure
import com.relaychat.network.ChatGptAttempt
import com.relaychat.network.ChatGptCallback
import com.relaychat.network.ChatGptOAuth
import com.relaychat.network.InvalidChatGptGrant
import com.relaychat.network.hasChatGptGrant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID

internal data class ChatGptAccount(val client: String, val label: String, val signedIn: Boolean, val connected: Boolean)
internal data class ChatGptAccounts(
    val accounts: List<ChatGptAccount> = emptyList(), val active: String? = null,
    val firstUse: Boolean = false
) {
    val current get() = accounts.firstOrNull { it.client == active }
    val canChat get() = current?.connected == true
}

internal class ChatGptSessions(
    private val readState: () -> JSONObject,
    private val writeState: (JSONObject) -> Unit,
    private val oauth: ChatGptOAuth = ChatGptOAuth()
) {
    constructor(vault: KeyVault) : this(vault::chatGptState, vault::saveChatGptState)

    private fun accounts(state: JSONObject): JSONObject = state.optJSONObject("accounts") ?: JSONObject().also { state.put("accounts", it) }

    suspend fun snapshot(): ChatGptAccounts = withContext(Dispatchers.IO) {
        lock.withLock {
            val state = readState()
            val entries = accounts(state)
            ChatGptAccounts(entries.keys().asSequence().map { id ->
                val entry = entries.getJSONObject(id)
                val signedIn = entry.has("access_token")
                ChatGptAccount(id, entry.optString("email").ifBlank { "ChatGPT account" }, signedIn,
                    signedIn && hasChatGptGrant(entry.optString("scope")))
            }.toList(), state.optString("active").ifBlank { null }, entries.optJSONObject(state.optString("active"))?.optBoolean("welcomePending") == true)
        }
    }

    suspend fun acknowledge() = withContext(Dispatchers.IO) {
        lock.withLock {
            val state = readState()
            accounts(state).optJSONObject(state.optString("active"))?.put("welcomePending", false)
            writeState(state)
        }
    }

    suspend fun signIn(existing: String?, openBrowser: suspend (String) -> Unit) = withContext(Dispatchers.IO) {
        val (host, previous) = lock.withLock {
            val state = readState()
            val host = state.optString("host").ifBlank {
                "urn:uuid:${UUID.randomUUID()}".also { writeState(state.put("host", it)) }
            }
            host to existing?.let { accounts(state).getJSONObject(it) }
        }
        ChatGptCallback().use { callback ->
            val attempt = ChatGptAttempt(callback.redirect, existing)
            val hint = previous?.optString("id_token")?.takeIf(String::isNotBlank)
            val requestConsent = previous?.has("access_token") == true && !hasChatGptGrant(previous.optString("scope"))
            openBrowser(attempt.authorizationUrl(host, hint, requestConsent).toString())
            val grant = callback.await(attempt)
            val tokens = oauth.exchange(attempt, grant)
            val identity = oauth.identity(tokens.getString("id_token"), grant.clientId, attempt.nonce)
            val subject = identity.getString("sub")
            currentCoroutineContext().ensureActive()
            lock.withLock {
                val state = readState()
                val entries = accounts(state)
                val entry = entries.optJSONObject(grant.clientId) ?: JSONObject()
                require(!entry.has("sub") || entry.getString("sub") == subject)
                applyTokens(entry, tokens, initial = true)
                entry.put("sub", subject).put("email", identity.optString("email"))
                if (hasChatGptGrant(entry.optString("scope")) && !entry.optBoolean("welcomed")) {
                    entry.put("welcomePending", true)
                    entry.put("welcomed", true)
                }
                entries.put(grant.clientId, entry)
                state.put("active", grant.clientId)
                writeState(state)
            }
        }
    }

    suspend fun accessToken(): String = withContext(Dispatchers.IO) {
        lock.withLock {
            val state = readState()
            val id = state.optString("active")
            val session = accounts(state).optJSONObject(id)
            if (session == null || !session.has("access_token") || !hasChatGptGrant(session.optString("scope")))
                throw ChatFailure("Connect your ChatGPT plan in Settings → Providers.")
            if (session.getLong("expiresAt") <= System.currentTimeMillis() + 60_000) {
                val refresh = session.optString("refresh_token")
                if (refresh.isEmpty()) throw ChatFailure("Sign in again to renew your ChatGPT connection.")
                try {
                    val tokens = oauth.refresh(id, refresh)
                    applyTokens(session, tokens, initial = false)
                    writeState(state)
                } catch (failure: ChatFailure) {
                    throw failure
                } catch (_: InvalidChatGptGrant) {
                    clearCredentials(session)
                    state.remove("active")
                    writeState(state)
                    throw ChatFailure("Your ChatGPT connection has expired. Sign in again in Providers.")
                } catch (_: java.io.IOException) {
                    throw ChatFailure("Couldn’t reach OpenAI to renew your ChatGPT connection. Try again.")
                }
            }
            if (!hasChatGptGrant(session.getString("scope"))) throw ChatFailure("Authorize ChatGPT plan usage in Providers.")
            session.getString("access_token")
        }
    }

    suspend fun signOut(id: String): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val state = readState()
            val account = accounts(state).getJSONObject(id)
            val refresh = account.optString("refresh_token")
            val revoked = refresh.isEmpty() || runCatching { oauth.revoke(id, refresh) }.isSuccess
            clearCredentials(account)
            if (state.optString("active") == id) {
                state.remove("active")
            }
            writeState(state)
            revoked
        }
    }

    private fun clearCredentials(account: JSONObject) {
        for (field in listOf("access_token", "refresh_token", "id_token", "scope", "expiresAt")) account.remove(field)
    }

    private fun applyTokens(account: JSONObject, tokens: JSONObject, initial: Boolean) {
        require(tokens.getString("token_type").equals("Bearer", ignoreCase = true))
        val access = tokens.getString("access_token")
        val lifetime = tokens.getLong("expires_in")
        require(access.isNotBlank() && lifetime in 1..86400)
        val scope = if (!initial && !tokens.has("scope")) account.getString("scope") else tokens.getString("scope")
        val refresh = tokens.optString("refresh_token")
        require(!scope.split(' ').contains("offline_access") || refresh.isNotBlank())
        account.put("access_token", access).put("scope", scope)
            .put("expiresAt", System.currentTimeMillis() + lifetime * 1000)
        if (refresh.isNotBlank()) account.put("refresh_token", refresh) else account.remove("refresh_token")
        if (initial) account.put("id_token", tokens.getString("id_token"))
    }

    private companion object {
        // WorkManager and the foreground ViewModel share the same rotating refresh token.
        val lock = Mutex()
    }
}
