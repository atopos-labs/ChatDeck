package com.relaychat.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

internal const val MAX_MCP_SERVERS = 8

internal enum class McpTransport(val label: String) {
    HTTP("Streamable HTTP"), SSE("Legacy SSE")
}

internal class McpServer(
    val id: String,
    val name: String,
    val url: String,
    val transport: McpTransport,
    val token: String,
    val enabled: Boolean
) {
    fun validated(): McpServer {
        val name = name.trim()
        val url = url.trim()
        val endpoint = url.toHttpUrlOrNull()
        val token = token.trim()
        require(name.length in 1..80 && name.none { it.isISOControl() }) { "Enter a server name up to 80 characters." }
        require(endpoint != null && url.length <= 2_048 && url.startsWith("https://", ignoreCase = true) &&
            url.none { it.isWhitespace() || it.isISOControl() || it == '\\' } &&
            endpoint.username.isEmpty() && endpoint.password.isEmpty() && endpoint.fragment == null) {
            "Enter an HTTPS endpoint without a login or fragment."
        }
        require(token.length <= 8_192 && token.all { it in '!'..'~' }) { "Enter a valid bearer token." }
        return McpServer(id, name, endpoint.toString(), transport, token, enabled)
    }

    fun withEnabled(enabled: Boolean) = McpServer(id, name, url, transport, token, enabled)

    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("url", url)
        .put("transport", transport.name).put("token", token).put("enabled", enabled)

    companion object {
        fun fromJson(json: JSONObject) = McpServer(
            json.getString("id"), json.getString("name"), json.getString("url"),
            McpTransport.valueOf(json.getString("transport")), json.optString("token"), json.optBoolean("enabled")
        ).validated()
    }
}
