package com.relaychat.network

import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.math.BigInteger
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import java.util.concurrent.TimeUnit

internal const val CHATGPT_USAGE_URL = "https://chatgpt.com/settings/usage"
internal const val CHATGPT_RESOURCE = "https://api.openai.com/v1"
internal const val DYNAMIC_CLIENT = "dynamic_agent_client"
private const val ISSUER = "https://auth.openai.com"
private val planScopes = setOf("resource.invoke", "chatgpt.tokens.use.direct")
private val requestedScopes = "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct"
private val random = SecureRandom()

internal fun urlBase64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
private fun secret(): String = urlBase64(ByteArray(32).also(random::nextBytes))
internal fun hasChatGptGrant(scope: String): Boolean = scope.split(' ').containsAll(planScopes)

internal class ChatGptAttempt(
    val redirect: HttpUrl, val previousClient: String?, val state: String = secret(),
    val nonce: String = secret(), val verifier: String = secret()
) {
    fun authorizationUrl(hostId: String, idHint: String?, requestConsent: Boolean): HttpUrl =
        "$ISSUER/api/accounts/authorize".toHttpUrl().newBuilder().apply {
            addQueryParameter("client_id", previousClient ?: DYNAMIC_CLIENT)
            if (previousClient == null) addQueryParameter("agent_name_hint", "ChatDeck")
            if (previousClient != null && idHint != null) addQueryParameter("id_token_hint", idHint)
            if (requestConsent) addQueryParameter("prompt", "consent")
            addQueryParameter("ext_agent_host_id", hostId)
            addQueryParameter("response_type", "code")
            addQueryParameter("redirect_uri", redirect.toString())
            addQueryParameter("scope", requestedScopes)
            addQueryParameter("resource", CHATGPT_RESOURCE)
            addQueryParameter("state", state)
            addQueryParameter("nonce", nonce)
            addQueryParameter("code_challenge_method", "S256")
            addQueryParameter("code_challenge", urlBase64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray())))
        }.build()

    fun grant(callback: HttpUrl): ChatGptGrant {
        require(callback.newBuilder().query(null).build() == redirect)
        require(callback.queryParameterValues("state") == listOf(state))
        if (callback.queryParameter("error") != null) throw ChatFailure("ChatGPT sign-in was declined. Your connection was not changed.")
        val code = callback.queryParameterValues("code").singleOrNull()?.takeIf { it.isNotBlank() }
            ?: throw ChatFailure("ChatGPT returned an incomplete sign-in. Try again.")
        val clients = callback.queryParameterValues("client_id")
        val client = if (clients.isEmpty()) previousClient else clients.singleOrNull()
        require(!client.isNullOrBlank() && client != DYNAMIC_CLIENT && client.length <= 256)
        require(previousClient == null || previousClient == client)
        return ChatGptGrant(client, code)
    }
}

internal class ChatGptGrant(val clientId: String, val code: String)
internal class InvalidChatGptGrant : IOException()

internal class ChatGptOAuth(
    private val client: OkHttpClient = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
) {
    private val invalidRefreshErrors = setOf("invalid_grant", "invalid_refresh_token", "token_expired",
        "refresh_token_expired", "refresh_token_invalidated", "refresh_token_reused")

    private fun form(vararg fields: Pair<String, String>) =
        FormBody.Builder().apply { fields.forEach { (name, value) -> add(name, value) } }.build()

    fun exchange(attempt: ChatGptAttempt, grant: ChatGptGrant): JSONObject = token(form(
        "grant_type" to "authorization_code", "client_id" to grant.clientId, "code" to grant.code,
        "code_verifier" to attempt.verifier, "redirect_uri" to attempt.redirect.toString(), "resource" to CHATGPT_RESOURCE
    ))

    fun refresh(clientId: String, renewable: String): JSONObject = token(form(
        "grant_type" to "refresh_token", "client_id" to clientId, "refresh_token" to renewable,
        "resource" to CHATGPT_RESOURCE
    ))

    private fun token(body: FormBody): JSONObject =
        fetch(Request.Builder().url("$ISSUER/api/accounts/oauth/token").post(body).build())

    fun identity(idToken: String, clientId: String, nonce: String): JSONObject {
        val keys = fetch(Request.Builder().url("$ISSUER/.well-known/jwks.json").build()).getJSONArray("keys")
        return validateChatGptIdentity(idToken, keys, clientId, nonce, System.currentTimeMillis() / 1000)
    }

    fun revoke(clientId: String, refresh: String) {
        val discovery = fetch(Request.Builder().url("$ISSUER/.well-known/openid-configuration").build())
        val endpoint = discovery.getString("revocation_endpoint").toHttpUrl()
        require(discovery.getString("issuer") == ISSUER && endpoint.isHttps && endpoint.host == "auth.openai.com" && endpoint.port == 443)
        val request = Request.Builder().url(endpoint).post(form("client_id" to clientId,
            "token_type_hint" to "refresh_token", "token" to refresh)).build()
        client.newCall(request).execute().use { if (!it.isSuccessful) throw IOException("Revocation unavailable") }
    }

    private fun fetch(request: Request): JSONObject = client.newCall(request).execute().use { response ->
        val body = response.peekBody(128 * 1024L).string()
        if (!response.isSuccessful) {
            val error = runCatching { JSONObject(body).get("error") }.getOrNull()
            val code = if (error is JSONObject) error.optString("code") else error
            if (response.code in 400..401 && code in invalidRefreshErrors)
                throw InvalidChatGptGrant()
            throw ChatFailure("OpenAI could not complete authentication (HTTP ${response.code}). Try again.")
        }
        JSONObject(body)
    }
}

internal fun validateChatGptIdentity(jwt: String, keys: JSONArray, clientId: String, nonce: String, now: Long): JSONObject {
    val parts = jwt.split('.')
    require(parts.size == 3 && jwt.length <= 64 * 1024)
    val decode = Base64.getUrlDecoder()
    val header = JSONObject(decode.decode(parts[0]).decodeToString())
    require(header.getString("alg") == "RS256")
    val kid = header.getString("kid")
    val key = (0 until keys.length()).map { keys.getJSONObject(it) }.single {
        it.optString("kid") == kid && it.optString("kty") == "RSA" && it.optString("use", "sig") == "sig" &&
            it.optString("alg", "RS256") == "RS256"
    }
    val modulus = BigInteger(1, decode.decode(key.getString("n")))
    require(modulus.bitLength() >= 2048)
    val publicKey = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(modulus, BigInteger(1, decode.decode(key.getString("e")))))
    require(Signature.getInstance("SHA256withRSA").run {
        initVerify(publicKey)
        update("${parts[0]}.${parts[1]}".toByteArray(Charsets.US_ASCII))
        verify(decode.decode(parts[2]))
    })
    val claims = JSONObject(decode.decode(parts[1]).decodeToString())
    val aud = claims.get("aud")
    val audiences = if (aud is JSONArray) (0 until aud.length()).map(aud::getString) else listOf(aud as String)
    require(clientId in audiences && (audiences.size == 1 || claims.has("azp")))
    require(!claims.has("azp") || claims.getString("azp") == clientId)
    require(claims.getString("iss") == ISSUER && claims.getString("nonce") == nonce)
    require(claims.getLong("exp") > now && claims.getLong("iat") <= now + 60 && claims.optLong("nbf", 0) <= now + 60)
    require(claims.getString("sub").isNotBlank())
    return claims
}
