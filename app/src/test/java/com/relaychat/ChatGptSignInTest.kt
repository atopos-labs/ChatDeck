package com.relaychat

import com.relaychat.network.ChatFailure
import com.relaychat.network.ChatGptAttempt
import com.relaychat.network.ChatGptOAuth
import com.relaychat.network.urlBase64
import com.relaychat.network.validateChatGptIdentity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.concurrent.atomic.AtomicInteger

class ChatGptSignInTest {
    private val redirect = "http://127.0.0.1:1455/auth/callback".toHttpUrl()
    private val scopes = "openid offline_access resource.invoke chatgpt.tokens.use.direct"
    private val clientId = "issued-client"
    private val now = System.currentTimeMillis() / 1000
    private val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val publicKey = keyPair.public as RSAPublicKey
    private val keys = JSONArray().put(JSONObject().put("kty", "RSA").put("kid", "fixture")
        .put("n", urlBase64(publicKey.modulus.toByteArray())).put("e", urlBase64(publicKey.publicExponent.toByteArray())))

    private fun identity(nonce: String) = JSONObject().put("iss", "https://auth.openai.com")
        .put("aud", clientId).put("sub", "fixture-user").put("email", "fixture@example.com")
        .put("nonce", nonce).put("iat", now).put("exp", now + 3600)

    private fun sign(claims: JSONObject): String {
        val header = urlBase64("""{"alg":"RS256","kid":"fixture"}""".toByteArray())
        val body = header + "." + urlBase64(claims.toString().toByteArray())
        val signature = Signature.getInstance("SHA256withRSA").apply {
            initSign(keyPair.private)
            update(body.toByteArray())
        }.sign()
        return body + "." + urlBase64(signature)
    }

    @Test fun authorizationUsesPkceAndBindsTheReturnedClient() {
        val attempt = ChatGptAttempt(redirect, null, "state", "nonce", "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk")
        val url = attempt.authorizationUrl("host", null, false)
        assertEquals("S256", url.queryParameter("code_challenge_method"))
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", url.queryParameter("code_challenge"))
        assertEquals("dynamic_agent_client", url.queryParameter("client_id"))
        assertEquals("ChatDeck", url.queryParameter("agent_name_hint"))
        val callback = redirect.newBuilder().addQueryParameter("state", "state").addQueryParameter("code", "code").build()
        assertThrows(IllegalArgumentException::class.java) { attempt.grant(callback) }
        val issued = callback.newBuilder().addQueryParameter("client_id", clientId).build()
        assertEquals(clientId, attempt.grant(issued).clientId)
        assertThrows(IllegalArgumentException::class.java) { attempt.grant(issued.newBuilder().addQueryParameter("state", "state").build()) }
        val returning = ChatGptAttempt(redirect, clientId, "state")
        assertEquals(clientId, returning.grant(callback).clientId)
        assertThrows(IllegalArgumentException::class.java) { returning.grant(issued.newBuilder().setQueryParameter("client_id", "wrong").build()) }
        assertThrows(ChatFailure::class.java) { returning.grant(callback.newBuilder().addQueryParameter("error", "access_denied").build()) }
        val reauth = returning.authorizationUrl("host", "identity-hint", true)
        assertNull(reauth.queryParameter("agent_name_hint"))
        assertEquals("identity-hint", reauth.queryParameter("id_token_hint"))
        assertEquals("consent", reauth.queryParameter("prompt"))
    }

    @Test fun verifiesSignedIdentityBeforeAcceptingClaims() {
        val good = identity("nonce")
        assertEquals("fixture-user", validateChatGptIdentity(sign(good), keys, clientId, "nonce", now).getString("sub"))
        for ((field, value) in listOf("iss" to "elsewhere", "aud" to "wrong", "nonce" to "wrong", "exp" to now,
                "azp" to "other-client", "nbf" to now + 600, "sub" to "")) {
            assertThrows(IllegalArgumentException::class.java) {
                validateChatGptIdentity(sign(JSONObject(good.toString()).put(field, value)), keys, clientId, "nonce", now)
            }
        }
        val forged = sign(good).split('.').toMutableList()
        forged[1] = urlBase64(good.put("sub", "someone-else").toString().toByteArray())
        assertThrows(IllegalArgumentException::class.java) { validateChatGptIdentity(forged.joinToString("."), keys, clientId, "nonce", now) }
    }

    @Test fun missingPlanPermissionBlocksInferenceLocally() = runBlocking {
        val entry = JSONObject().put("scope", "openid profile").put("access_token", "identity-only")
        val state = JSONObject().put("active", clientId).put("accounts", JSONObject().put(clientId, entry))
        val sessions = ChatGptSessions({ state }, { error("Unexpected write") })
        assertTrue(sessions.snapshot().current!!.signedIn)
        assertFalse(sessions.snapshot().canChat)
        assertTrue(runCatching { sessions.accessToken() }.exceptionOrNull() is ChatFailure)
    }

    @Test fun temporaryRefreshErrorsPreserveTheSessionAndRevocationRequiresNewConsent() = runBlocking {
        val entry = JSONObject().put("scope", scopes).put("expiresAt", 1)
            .put("access_token", "expired").put("refresh_token", "renewable")
        var disk = JSONObject().put("active", clientId).put("accounts", JSONObject().put(clientId, entry)).toString()
        var status = 503
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).code(status).message("Fixture").protocol(Protocol.HTTP_1_1)
                .body("""{"error":{"code":"refresh_token_invalidated"}}""".toResponseBody("application/json".toMediaType())).build()
        }.build()
        val sessions = ChatGptSessions({ JSONObject(disk) }, { disk = it.toString() }, ChatGptOAuth(client))
        assertTrue(runCatching { sessions.accessToken() }.exceptionOrNull() is ChatFailure)
        assertTrue(sessions.snapshot().canChat)
        status = 400
        assertTrue(runCatching { sessions.accessToken() }.exceptionOrNull() is ChatFailure)
        assertFalse(sessions.snapshot().accounts.single().signedIn)
        assertNull(sessions.snapshot().active)
        assertFalse(JSONObject(disk).getJSONObject("accounts").getJSONObject(clientId).has("refresh_token"))
    }

    @Test fun browserCallbackRotationAndSignOutShareOneSession() = runBlocking {
        val browser = OkHttpClient()
        val refreshes = AtomicInteger()
        var nonce = ""
        var expectedRedirect = ""
        var revoked = false
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val fields = req.body as? FormBody
            fun field(name: String) = fields?.let { form -> (0 until form.size).firstOrNull { form.name(it) == name }?.let(form::value) }
            val json = when (req.url.encodedPath) {
                "/api/accounts/oauth/token" -> {
                    assertEquals(clientId, field("client_id"))
                    assertEquals("https://api.openai.com/v1", field("resource"))
                    if (field("grant_type") == "authorization_code") {
                        assertEquals(expectedRedirect, field("redirect_uri"))
                        assertFalse(field("code_verifier").isNullOrBlank())
                        JSONObject().put("access_token", "initial").put("refresh_token", "first")
                            .put("scope", scopes).put("expires_in", 10).put("id_token", sign(identity(nonce)))
                    } else {
                        assertEquals("first", field("refresh_token"))
                        refreshes.incrementAndGet()
                        JSONObject().put("access_token", "fresh").put("refresh_token", "second").put("expires_in", 3600)
                    }.put("token_type", "Bearer")
                }
                "/.well-known/jwks.json" -> JSONObject().put("keys", keys)
                "/.well-known/openid-configuration" -> JSONObject().put("issuer", "https://auth.openai.com")
                    .put("revocation_endpoint", "https://auth.openai.com/api/accounts/oauth/revoke")
                "/api/accounts/oauth/revoke" -> {
                    assertEquals("second", field("token"))
                    assertEquals(clientId, field("client_id"))
                    revoked = true
                    JSONObject()
                }
                else -> error("Unexpected OAuth request")
            }
            Response.Builder().request(req).code(200).message("OK").protocol(Protocol.HTTP_1_1)
                .body(json.toString().toResponseBody("application/json".toMediaType())).build()
        }.build()
        var disk = "{}"
        fun sessions() = ChatGptSessions({ JSONObject(disk) }, { disk = it.toString() }, ChatGptOAuth(client))
        val manager = sessions()
        manager.signIn(null) { address ->
            val url = address.toHttpUrl()
            nonce = url.queryParameter("nonce")!!
            expectedRedirect = url.queryParameter("redirect_uri")!!
            val callback = expectedRedirect.toHttpUrl().newBuilder().addQueryParameter("client_id", clientId)
                .addQueryParameter("code", "fixture-code")
            launch(Dispatchers.IO) {
                fun visit(url: HttpUrl): Int = browser.newCall(Request.Builder().url(url).build()).execute().use { it.code }
                assertEquals(400, visit(callback.setQueryParameter("state", "unrelated").build()))
                assertEquals(200, visit(callback.setQueryParameter("state", url.queryParameter("state")).build()))
            }
        }
        assertTrue(manager.snapshot().canChat)
        assertTrue(manager.snapshot().firstUse)
        manager.acknowledge()
        assertFalse(sessions().snapshot().firstUse)
        val tokens = (1..4).map { async(Dispatchers.IO) { sessions().accessToken() } }.awaitAll()
        assertEquals(setOf("fresh"), tokens.toSet())
        assertEquals(1, refreshes.get())
        assertTrue(manager.signOut(clientId))
        assertTrue(revoked)
        assertFalse(sessions().snapshot().canChat)
        assertEquals("fixture@example.com", sessions().snapshot().accounts.single().label)
        val saved = JSONObject(disk).getJSONObject("accounts").getJSONObject(clientId)
        assertFalse(saved.has("refresh_token"))
        assertFalse(saved.has("access_token"))
        assertFalse(saved.has("id_token"))
        Unit
    }
}
