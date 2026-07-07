package com.workflow.orchestrator.core.ai.providers.openai

import com.workflow.orchestrator.core.ai.dto.ChatMessage
import com.workflow.orchestrator.core.ai.dto.ContentPart
import com.workflow.orchestrator.core.ai.dto.FunctionCall
import com.workflow.orchestrator.core.ai.dto.FunctionDefinition
import com.workflow.orchestrator.core.ai.dto.FunctionParameters
import com.workflow.orchestrator.core.ai.dto.NativeToolResultBlock
import com.workflow.orchestrator.core.ai.dto.ParameterProperty
import com.workflow.orchestrator.core.ai.dto.ToolCall
import com.workflow.orchestrator.core.ai.dto.ToolDefinition
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Unit tests for [OpenAiRequestMapper] — asserts the neutral [ChatMessage] history serialises to the
 * exact OpenAI Chat Completions request shape (system-in-messages, tool-result shape, assistant
 * `tool_calls[]`, multimodal `image_url` data URIs, native `tools[]` passthrough, `stream_options`).
 */
class OpenAiRequestMapperTest {

    // Same serializer config as OpenAiHttpClient: null fields omitted, defaults emitted.
    private val wire = Json {
        explicitNulls = false
        encodeDefaults = true
    }

    private fun encode(request: OpenAiChatRequest): JsonObject =
        wire.parseToJsonElement(wire.encodeToString(OpenAiChatRequest.serializer(), request)).jsonObject

    private val noImages: (String) -> Pair<String, String>? = { null }

    private fun readFileTool() = ToolDefinition(
        function = FunctionDefinition(
            name = "read_file",
            description = "Read a file",
            parameters = FunctionParameters(
                properties = mapOf("path" to ParameterProperty(type = "string", description = "path")),
                required = listOf("path"),
            ),
        ),
    )

    @Test
    fun `system message stays in the messages array as a string content`() {
        val req = OpenAiRequestMapper.build(
            messages = listOf(
                ChatMessage(role = "system", content = "You are helpful"),
                ChatMessage(role = "user", content = "hello"),
            ),
            tools = null,
            model = "gpt-4o",
            maxTokens = null,
            temperature = 0.0,
            imageBytes = noImages,
        )
        val obj = encode(req)
        val messages = obj["messages"]!!.jsonArray
        assertEquals(2, messages.size)
        assertEquals("system", messages[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("You are helpful", messages[0].jsonObject["content"]!!.jsonPrimitive.content)
        assertEquals("hello", messages[1].jsonObject["content"]!!.jsonPrimitive.content)
    }

    @Test
    fun `assistant tool call and tool result serialise to the OpenAI history shape`() {
        val req = OpenAiRequestMapper.build(
            messages = listOf(
                ChatMessage(
                    role = "assistant",
                    content = "let me check",
                    toolCalls = listOf(
                        ToolCall(id = "call_1", function = FunctionCall("read_file", """{"path":"a.kt"}""")),
                    ),
                ),
                ChatMessage(role = "tool", toolCallId = "call_1", content = "file contents"),
            ),
            tools = null,
            model = "gpt-4o",
            maxTokens = null,
            temperature = 0.0,
            imageBytes = noImages,
        )
        val messages = encode(req)["messages"]!!.jsonArray

        val assistant = messages[0].jsonObject
        assertEquals("assistant", assistant["role"]!!.jsonPrimitive.content)
        assertEquals("let me check", assistant["content"]!!.jsonPrimitive.content)
        val toolCall = assistant["tool_calls"]!!.jsonArray[0].jsonObject
        assertEquals("call_1", toolCall["id"]!!.jsonPrimitive.content)
        assertEquals("function", toolCall["type"]!!.jsonPrimitive.content)
        assertEquals("read_file", toolCall["function"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertEquals("""{"path":"a.kt"}""", toolCall["function"]!!.jsonObject["arguments"]!!.jsonPrimitive.content)

        val tool = messages[1].jsonObject
        assertEquals("tool", tool["role"]!!.jsonPrimitive.content)
        assertEquals("call_1", tool["tool_call_id"]!!.jsonPrimitive.content)
        assertEquals("file contents", tool["content"]!!.jsonPrimitive.content)
    }

    @Test
    fun `multimodal user turn maps parts to a content array with an image_url data URI`() {
        val req = OpenAiRequestMapper.build(
            messages = listOf(
                ChatMessage(
                    role = "user",
                    parts = listOf(
                        ContentPart.Text("look at this"),
                        ContentPart.Image(sha256 = "abc", mime = "image/png"),
                    ),
                ),
            ),
            tools = null,
            model = "gpt-4o",
            maxTokens = null,
            temperature = 0.0,
            imageBytes = { sha -> if (sha == "abc") "image/png" to "QUJD" else null },
        )
        val content = encode(req)["messages"]!!.jsonArray[0].jsonObject["content"]
        assertTrue(content is JsonArray, "multimodal content must be an array")
        val parts = content!!.jsonArray
        assertEquals("text", parts[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("look at this", parts[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals("image_url", parts[1].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals(
            "data:image/png;base64,QUJD",
            parts[1].jsonObject["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun `an unresolved image is skipped, leaving only the text part`() {
        val req = OpenAiRequestMapper.build(
            messages = listOf(
                ChatMessage(
                    role = "user",
                    parts = listOf(
                        ContentPart.Text("hi"),
                        ContentPart.Image(sha256 = "missing", mime = "image/png"),
                    ),
                ),
            ),
            tools = null,
            model = "gpt-4o",
            maxTokens = null,
            temperature = 0.0,
            imageBytes = noImages,
        )
        val parts = encode(req)["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonArray
        assertEquals(1, parts.size, "the unresolved image part must be dropped")
        assertEquals("text", parts[0].jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `tools pass through natively and stream_options requests usage`() {
        val req = OpenAiRequestMapper.build(
            messages = listOf(ChatMessage(role = "user", content = "hi")),
            tools = listOf(readFileTool()),
            model = "gpt-4o",
            maxTokens = 4096,
            temperature = 0.3,
            imageBytes = noImages,
        )
        val obj = encode(req)

        assertEquals("gpt-4o", obj["model"]!!.jsonPrimitive.content)
        assertEquals(true, obj["stream"]!!.jsonPrimitive.booleanOrNull)
        assertEquals(0.3, obj["temperature"]!!.jsonPrimitive.content.toDouble())
        assertEquals(4096, obj["max_tokens"]!!.jsonPrimitive.content.toInt())
        assertEquals(true, obj["stream_options"]!!.jsonObject["include_usage"]!!.jsonPrimitive.booleanOrNull)

        val tool = obj["tools"]!!.jsonArray[0].jsonObject
        assertEquals("function", tool["type"]!!.jsonPrimitive.content)
        assertEquals("read_file", tool["function"]!!.jsonObject["name"]!!.jsonPrimitive.content)
    }

    @Test
    fun `null max_tokens is omitted from the wire`() {
        val req = OpenAiRequestMapper.build(
            messages = listOf(ChatMessage(role = "user", content = "hi")),
            tools = null,
            model = "llama3.1",
            maxTokens = null,
            temperature = 0.0,
            imageBytes = noImages,
        )
        assertNull(encode(req)["max_tokens"], "null max_tokens must not appear on the wire")
    }

    @Test
    fun `includeUsage=false omits stream_options entirely`() {
        val req = OpenAiRequestMapper.build(
            messages = listOf(ChatMessage(role = "user", content = "hi")),
            tools = null,
            model = "gpt-4o",
            maxTokens = null,
            temperature = 0.0,
            includeUsage = false,
            imageBytes = noImages,
        )
        assertNull(encode(req)["stream_options"], "include_usage=false must omit stream_options")
    }

    @Test
    fun `tool result down-converts from native tool_result_blocks when the flat fields are absent`() {
        val req = OpenAiRequestMapper.build(
            messages = listOf(
                ChatMessage(
                    role = "tool",
                    protocol = "native",
                    toolResultBlocks = listOf(
                        NativeToolResultBlock(toolUseId = "call_9", content = "native result"),
                    ),
                ),
            ),
            tools = null,
            model = "gpt-4o",
            maxTokens = null,
            temperature = 0.0,
            imageBytes = noImages,
        )
        val tool = encode(req)["messages"]!!.jsonArray[0].jsonObject
        assertEquals("call_9", tool["tool_call_id"]!!.jsonPrimitive.content)
        assertEquals("native result", (tool["content"] as JsonPrimitive).content)
    }
}
