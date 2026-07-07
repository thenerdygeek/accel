package com.workflow.orchestrator.core.ai.dto

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Byte-identity pin (spec §5 B2): the four new structured ChatMessage fields must be OMITTED from
 * the Sourcegraph wire whenever they are null. The SG serializer config is encodeDefaults=true +
 * explicitNulls=false, so a null default is dropped but a non-null default would leak.
 */
class ChatMessageByteIdentityTest {

    // Mirror of SourcegraphChatClient.kt:60 / SourcegraphCompletionsStreamClient.kt:68.
    private val sgJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

    @Test
    fun `text-only ChatMessage serializes without any new structured fields`() {
        val msg = ChatMessage(role = "user", content = "hello")
        val wire = sgJson.encodeToString(msg)
        assertEquals("""{"role":"user","content":"hello"}""", wire)
    }

    @Test
    fun `tool-role ChatMessage serializes with no structured leakage`() {
        val msg = ChatMessage(role = "tool", content = "RESULT", toolCallId = "call_1")
        val wire = sgJson.encodeToString(msg)
        assertEquals("""{"role":"tool","content":"RESULT","tool_call_id":"call_1"}""", wire)
    }

    @Test
    fun `new fields default to null`() {
        val msg = ChatMessage(role = "assistant", content = "x")
        assert(msg.protocol == null)
        assert(msg.toolUseBlocks == null)
        assert(msg.toolResultBlocks == null)
        assert(msg.thinkingBlocks == null)
    }
}
