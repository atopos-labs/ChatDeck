package com.relaychat.network

import com.relaychat.data.ReplySource
import com.relaychat.data.ReplyTool
import com.relaychat.data.ReplyUsage

sealed interface ChatStreamEvent {
    data class TextDelta(val text: String) : ChatStreamEvent
    data class ReasoningDelta(val text: String) : ChatStreamEvent
    data class Usage(val usage: ReplyUsage) : ChatStreamEvent
    data class Tool(val tool: ReplyTool) : ChatStreamEvent
    data class Source(val source: ReplySource) : ChatStreamEvent
}
