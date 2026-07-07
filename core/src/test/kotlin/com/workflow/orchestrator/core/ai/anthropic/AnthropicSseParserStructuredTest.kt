package com.workflow.orchestrator.core.ai.anthropic

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AnthropicSseParserStructuredTest {

    private fun parse(sse: String): AnthropicSseParser.Result =
        AnthropicSseParser.parse(sse.trimIndent().lineSequence()) { /* live stream ignored */ }

    @Test
    fun `structured tool_use, thinking+signature, and prose are surfaced on the Result`() {
        val r = parse(
            """
            event: content_block_start
            data: {"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}
            event: content_block_delta
            data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Reading."}}
            event: content_block_stop
            data: {"type":"content_block_stop","index":0}
            event: content_block_start
            data: {"type":"content_block_start","index":1,"content_block":{"type":"thinking","thinking":""}}
            event: content_block_delta
            data: {"type":"content_block_delta","index":1,"delta":{"type":"thinking_delta","thinking":"reason"}}
            event: content_block_delta
            data: {"type":"content_block_delta","index":1,"delta":{"type":"signature_delta","signature":"sig-abc"}}
            event: content_block_stop
            data: {"type":"content_block_stop","index":1}
            event: content_block_start
            data: {"type":"content_block_start","index":2,"content_block":{"type":"tool_use","id":"toolu_1","name":"read_file"}}
            event: content_block_delta
            data: {"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"{\"path\":\"F.kt\"}"}}
            event: content_block_stop
            data: {"type":"content_block_stop","index":2}
            event: message_delta
            data: {"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":12}}
            event: message_stop
            data: {"type":"message_stop"}
            """,
        )
        assertEquals("Reading.", r.proseText)
        assertEquals(1, r.thinkingBlocks.size)
        assertEquals("reason", r.thinkingBlocks[0].thinking)
        assertEquals("sig-abc", r.thinkingBlocks[0].signature)
        assertEquals(1, r.toolUseBlocks.size)
        assertEquals("toolu_1", r.toolUseBlocks[0].id)
        assertEquals("read_file", r.toolUseBlocks[0].name)
        assertEquals("""{"path":"F.kt"}""", r.toolUseBlocks[0].inputJson)
    }

    @Test
    fun `redacted_thinking block is surfaced with redacted=true and opaque data`() {
        val r = parse(
            """
            event: content_block_start
            data: {"type":"content_block_start","index":0,"content_block":{"type":"redacted_thinking","data":"blob-123"}}
            event: content_block_stop
            data: {"type":"content_block_stop","index":0}
            event: message_delta
            data: {"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":3}}
            event: message_stop
            data: {"type":"message_stop"}
            """,
        )
        assertEquals(1, r.thinkingBlocks.size)
        assertEquals(true, r.thinkingBlocks[0].redacted)
        assertEquals("blob-123", r.thinkingBlocks[0].thinking)
        org.junit.jupiter.api.Assertions.assertNull(r.thinkingBlocks[0].signature)
    }

    @Test
    fun `refusal stop_reason captures stop_details`() {
        val r = parse(
            """
            event: message_delta
            data: {"type":"message_delta","delta":{"stop_reason":"refusal","stop_details":{"type":"refusal"}},"usage":{"output_tokens":1}}
            event: message_stop
            data: {"type":"message_stop"}
            """,
        )
        assertEquals("refusal", r.finishReason)
        org.junit.jupiter.api.Assertions.assertNotNull(r.stopDetails)
        assertTrue(r.stopDetails!!.contains("refusal"))
    }
}
