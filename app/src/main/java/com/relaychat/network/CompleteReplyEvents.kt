package com.relaychat.network

import com.relaychat.data.ChatProtocol
import org.json.JSONArray
import org.json.JSONObject

/** Use the stream's reply and terminal handling for a completed JSON response. */
internal fun readCompleteReply(protocol: ChatProtocol, reply: JSONObject, consume: (ServerEvent) -> Boolean) {
    fun emit(type: String, body: JSONObject = JSONObject()) = consume(ServerEvent(type, body.toString()))
    if (!reply.isNull("error")) {
        emit("error", reply)
        return
    }
    when (protocol) {
        ChatProtocol.GEMINI -> emit("", reply)
        ChatProtocol.CHAT_COMPLETIONS -> {
            val choice = reply.optJSONArray("choices")?.optJSONObject(0) ?: return
            choice.optJSONObject("message")?.let { choice.put("delta", it) }
            emit("", reply)
        }
        ChatProtocol.MESSAGES -> {
            val content = reply.optJSONArray("content") ?: return
            for (index in 0 until content.length()) {
                val block = content.getJSONObject(index)
                val type = block.optString("type")
                val startBlock = JSONObject(block.toString())
                if (type == "text" || type == "thinking") startBlock.put(type, "")
                if (!emit("content_block_start", JSONObject().put("index", index).put("content_block", startBlock))) return
                if (type == "text" || type == "thinking") {
                    val delta = JSONObject().put("type", "${type}_delta").put(type, block.optString(type))
                    if (!emit("content_block_delta", JSONObject().put("index", index).put("delta", delta))) return
                }
                if (!emit("content_block_stop", JSONObject().put("index", index))) return
            }
            val delta = JSONObject().put("stop_reason", reply.optString("stop_reason"))
            val terminal = JSONObject().put("delta", delta).put("usage", reply.optJSONObject("usage"))
            if (emit("message_delta", terminal)) emit("message_stop")
        }
        ChatProtocol.RESPONSES -> {
            val output = reply.optJSONArray("output") ?: JSONArray()
            for (index in 0 until output.length()) {
                val item = output.getJSONObject(index)
                val parts = item.optJSONArray("content")
                if (item.optString("type") == "message" && parts != null) {
                    for (partIndex in 0 until parts.length()) {
                        val part = parts.getJSONObject(partIndex)
                        val type = part.optString("type")
                        if (type !in setOf("output_text", "refusal")) continue
                        val value = part.optString(if (type == "refusal") "refusal" else "text")
                        val delta = JSONObject().put("delta", value)
                            .put("item_id", item.optString("id")).put("content_index", partIndex)
                        if (!emit("response.$type.delta", delta)) return
                    }
                }
                // A complete item carries its own reasoning, citations, and tool metadata.
                if (!emit("response.output_item.done", JSONObject().put("output_index", index).put("item", item))) return
            }
            val type = when (reply.optString("status")) {
                "completed" -> "completed"
                "incomplete" -> "incomplete"
                else -> "failed"
            }
            emit("response.$type", JSONObject().put("response", reply))
        }
    }
}
