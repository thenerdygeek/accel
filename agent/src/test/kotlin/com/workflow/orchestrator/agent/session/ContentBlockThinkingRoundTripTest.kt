package com.workflow.orchestrator.agent.session

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ContentBlockThinkingRoundTripTest {
    private val json = MessageStateHandler.jsonForTesting()

    @Test
    fun `Thinking and RedactedThinking round-trip to the typed variants, not the Unsupported fallback`() {
        val msg = ApiMessage(
            role = ApiRole.ASSISTANT,
            content = listOf(
                ContentBlock.Thinking(thinking = "reasoning", signature = "sig-1"),
                ContentBlock.Text("prose"),
                ContentBlock.RedactedThinking(data = "opaque-blob"),
            ),
            protocol = "native",
        )
        val wire = json.encodeToString(ApiMessage.serializer(), msg)
        // discriminators land on the wire
        assertTrue(wire.contains("\"type\":\"thinking\""))
        assertTrue(wire.contains("\"redacted_thinking\""))
        val back = json.decodeFromString(ApiMessage.serializer(), wire)
        assertTrue(back.content[0] is ContentBlock.Thinking, "typed Thinking, not UnsupportedContentBlock")
        assertEquals("sig-1", (back.content[0] as ContentBlock.Thinking).signature)
        assertTrue(back.content[2] is ContentBlock.RedactedThinking)
        assertEquals("opaque-blob", (back.content[2] as ContentBlock.RedactedThinking).data)
        assertEquals("native", back.protocol)
    }
}
