package com.relaychat

import com.relaychat.data.ChatModel
import com.relaychat.data.ChatTurn
import com.relaychat.data.Provider
import com.relaychat.data.Role
import com.relaychat.network.ChatFailure
import com.relaychat.network.TavilySearch
import com.relaychat.network.WebSearchMode
import com.relaychat.network.searchMode
import com.relaychat.network.withSearchHits
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TavilySearchTest {
    @Test
    fun searchesWithOnlyBoundedQueryAndAddsSafeSourcesToLatestTurn() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"results":[
                {"url":"https://example.com/article","title":"Article","content":"A public excerpt"},
                {"url":"javascript:alert(1)","content":"Invalid URL"},
                {"url":"https://example.com/article","content":"Duplicate"},
                {"url":"https://example.org/page","title":"Page","content":"Another public excerpt"}
            ]}"""))
            val turns = listOf(ChatTurn(Role.USER, "Previous question"), ChatTurn(Role.USER, "q".repeat(450)))
            val hits = TavilySearch(endpoint = server.url("/search")).search("fixture-key", turns.last().text)
            val request = server.takeRequest()
            val json = JSONObject(request.body.readUtf8())
            assertEquals("POST", request.method)
            assertEquals("/search", request.path)
            assertEquals("Bearer fixture-key", request.getHeader("Authorization"))
            assertEquals("q".repeat(400), json.getString("query"))
            assertEquals(5, json.getInt("max_results"))
            assertFalse(json.getBoolean("include_raw_content"))
            assertEquals(listOf("https://example.com/article", "https://example.org/page"), hits.map { it.source.url })

            val requestTurns = turns.withSearchHits(hits)
            assertEquals(turns.first(), requestTurns.first())
            assertEquals("q".repeat(450), turns.last().text)
            assertTrue(requestTurns.last().text.contains("\"number\":2"))
            assertTrue(requestTurns.last().text.contains("Another public excerpt"))
        }
    }

    @Test
    fun doesNotExposeProviderErrorBody() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(429).setBody("Sensitive upstream details"))
            val search = TavilySearch(endpoint = server.url("/search"))
            val error = assertThrows(ChatFailure::class.java) {
                runBlocking { search.search("fixture-key", "A question") }
            }
            assertEquals(429, error.statusCode)
            assertFalse(error.message.orEmpty().contains("Sensitive upstream details"))
        }
    }

    @Test
    fun privateChatsNeverSelectTavily() {
        val native = ChatModel(Provider.OPENAI, "gpt-4.1-mini", "GPT")
        val fallback = ChatModel(Provider.OPENROUTER, "example", "Example")
        assertEquals(WebSearchMode.NATIVE, native.searchMode(tavilyConfigured = true, privateChat = true))
        assertEquals(WebSearchMode.TAVILY, fallback.searchMode(tavilyConfigured = true, privateChat = false))
        assertNull(fallback.searchMode(tavilyConfigured = true, privateChat = true))
        assertNull(fallback.searchMode(tavilyConfigured = false, privateChat = false))
    }
}
