package com.workflow.orchestrator.core.ai.anthropic

import com.workflow.orchestrator.core.ai.dto.ChatMessage
import com.workflow.orchestrator.core.ai.dto.ContentPart
import com.workflow.orchestrator.core.ai.dto.FunctionParameters
import com.workflow.orchestrator.core.ai.dto.ParameterProperty
import com.workflow.orchestrator.core.ai.dto.ToolDefinition
import kotlinx.serialization.json.Json

/**
 * Maps OpenAI-compatible [ChatMessage] / [ToolDefinition] history into an [AnthropicRequest]
 * for the Anthropic Messages API.
 *
 * Key mapping rules:
 * 1. `system`-role messages → top-level `system: List<TextBlock>`, each with an ephemeral
 *    `cache_control`. System messages are NOT included in `messages`.
 * 2. `tool`-role messages → `user` message carrying a `tool_result` block keyed by `toolCallId`.
 * 3. `assistant` messages with `toolCalls` → one `tool_use` block per call.
 * 4. `ContentPart.Image` → `image` block hydrated via the `imageBytes` lambda (skipped if null).
 * 5. `thinking`/`outputConfig` are set only when `thinkingEnabled = true`.
 * 6. No sampling parameters (temperature / top_p / top_k / budget_tokens) are emitted.
 *
 * Task 4 of Phase 4a (native Anthropic provider).
 */
object AnthropicRequestMapper {

    /**
     * Builds an [AnthropicRequest] from the supplied conversation state.
     *
     * @param messages      Full conversation history (OpenAI-compat roles).
     * @param tools         Tool definitions to advertise, or null for a tool-free request.
     * @param model         Bare model ID, e.g. `"claude-opus-4-8"`.
     * @param maxTokens     Maximum tokens the model may generate.
     * @param thinkingEnabled When true, adds adaptive thinking + output_config blocks.
     * @param effort        Effort level string forwarded to [OutputConfig] when thinking is on.
     * @param imageBytes    Resolver: `sha256 → Pair(mediaType, base64Data)?`. Returns null when
     *                      the attachment is unavailable; the image block is then skipped.
     */
    fun build(
        messages: List<ChatMessage>,
        tools: List<ToolDefinition>?,
        model: String,
        maxTokens: Int,
        thinkingEnabled: Boolean,
        effort: String,
        imageBytes: (String) -> Pair<String, String>?,
    ): AnthropicRequest {
        val systemBlocks = messages
            .filter { it.role == "system" }
            .map { msg ->
                TextBlock(
                    text = msg.content ?: "",
                    cacheControl = CacheControl(type = "ephemeral"),
                )
            }

        val nonSystem = messages.filter { it.role != "system" }
        val anthropicMessages = placeCacheBreakpoints(coalesceAndMap(nonSystem, imageBytes))

        val anthropicTools = tools
            ?.map { td ->
                AnthropicTool(
                    name = td.function.name,
                    description = td.function.description,
                    inputSchema = mapInputSchema(td.function.parameters),
                )
            }
            ?.takeIf { it.isNotEmpty() }

        return AnthropicRequest(
            model = model,
            system = systemBlocks,
            messages = anthropicMessages,
            tools = anthropicTools,
            maxTokens = maxTokens,
            thinking = if (thinkingEnabled) Thinking(type = "adaptive", display = "summarized") else null,
            outputConfig = if (thinkingEnabled) OutputConfig(effort = effort) else null,
        )
    }

    private const val CACHE_LOOKBACK_BLOCK_THRESHOLD = 15
    private const val CACHE_LOOKBACK_GUARD = 20

    /**
     * Breakpoint #2: ephemeral cache_control on the last content block of the last message
     * (~0.1× re-read of history per iteration). Breakpoint #3: an intermediate marker only when the
     * latest turn added ≥15 blocks AND total blocks exceed the 20-block lookback guard (a breakpoint
     * that is never read back is pure 1.25× write cost — the churn guard). Stateless per request.
     *
     * Note: on Opus 4.8 the minimum cacheable prefix is 4096 tokens — a breakpoint over a shorter
     * prefix silently does not cache. Placement is content-addressed, so a moved breakpoint is the
     * documented pattern, not a miss; no runtime token check is applied here. Breakpoint #1 lives on
     * the system block (4a); callers emit a single system block today, so #1 + #2 + #3 = 3 ≤ 4,
     * Anthropic's hard maximum of 4 cache_control markers; revisit if multi-system-block prompts are
     * ever introduced.
     */
    private fun placeCacheBreakpoints(messages: List<AnthropicMessage>): List<AnthropicMessage> {
        if (messages.isEmpty()) return messages
        val result = messages.toMutableList()

        // #2 — last block of the last message.
        val lastIdx = result.lastIndex
        val lastMsg = result[lastIdx]
        if (lastMsg.content.isNotEmpty()) {
            val newContent = lastMsg.content.toMutableList()
            val li = newContent.lastIndex
            newContent[li] = newContent[li].copy(cacheControl = CacheControl(type = "ephemeral"))
            result[lastIdx] = lastMsg.copy(content = newContent)
        }

        // #3 — churn guard: only when the latest turn is large AND total blocks exceed the lookback.
        val totalBlocks = result.sumOf { it.content.size }
        val latestTurnBlocks = result[lastIdx].content.size
        if (latestTurnBlocks >= CACHE_LOOKBACK_BLOCK_THRESHOLD && totalBlocks > CACHE_LOOKBACK_GUARD && lastIdx >= 1) {
            // Place on the last block of the penultimate message so the big latest turn is a fresh
            // suffix over a cached prefix boundary.
            val penIdx = lastIdx - 1
            val pen = result[penIdx]
            if (pen.content.isNotEmpty()) {
                val newContent = pen.content.toMutableList()
                val pi = newContent.lastIndex
                newContent[pi] = newContent[pi].copy(cacheControl = CacheControl(type = "ephemeral"))
                result[penIdx] = pen.copy(content = newContent)
            }
        }
        return result
    }

    /**
     * Map ChatMessages → AnthropicMessages, then merge any adjacent SAME-ROLE messages so the wire
     * never has two consecutive same-role turns (Anthropic 400s on that). This is a GENERAL
     * same-role guard, not tool-only — two independent triggers reach it:
     *   (a) N parallel tool results → N consecutive role="tool" ChatMessages, all mapping to
     *       role="user" → merged into ONE user message with N tool_result blocks (B1 coalescing).
     *   (b) a RESUMED history ending in a tool run + the resume-preamble user message appended at
     *       `AgentService.kt:3376` (`… + ChatMessage(role="user", content=finalPreamble)`) → a
     *       user (from the tool run) immediately followed by a real user message → merged into one.
     * The SG path gets this from `MessageSanitizer`; native needs its own guard.
     */
    private fun coalesceAndMap(
        messages: List<ChatMessage>,
        imageBytes: (String) -> Pair<String, String>?,
    ): List<AnthropicMessage> {
        // Phase 1: 1 ChatMessage → 1 AnthropicMessage (tool-role becomes a user tool_result message).
        val mapped = messages.map { msg ->
            if (msg.role == "tool") {
                val toolBlocks = msg.toolResultBlocks?.map { b ->
                    ContentBlock(
                        type = "tool_result",
                        toolUseId = b.toolUseId,
                        content = b.content,
                        isError = b.isError.takeIf { it },
                    )
                } ?: listOf(
                    ContentBlock(type = "tool_result", toolUseId = msg.toolCallId, content = msg.content),
                )
                AnthropicMessage(role = "user", content = toolBlocks)
            } else {
                mapMessage(msg, imageBytes)
            }
        }
        // Phase 2: fold adjacent same-role messages by concatenating their content-block lists.
        val out = mutableListOf<AnthropicMessage>()
        for (m in mapped) {
            val last = out.lastOrNull()
            if (last != null && last.role == m.role) {
                out[out.lastIndex] = last.copy(content = last.content + m.content)
            } else {
                out += m
            }
        }
        return out
    }

    private fun mapMessage(
        msg: ChatMessage,
        imageBytes: (String) -> Pair<String, String>?,
    ): AnthropicMessage = when (msg.role) {
        "tool" -> error("unreachable: coalesceAndMap consumes tool-role messages before mapMessage")
        "assistant" -> mapAssistantMessage(msg)
        else -> mapUserMessage(msg, imageBytes)
    }

    private fun mapAssistantMessage(msg: ChatMessage): AnthropicMessage {
        val blocks = mutableListOf<ContentBlock>()
        if (msg.protocol == "native" &&
            (!msg.thinkingBlocks.isNullOrEmpty() || !msg.toolUseBlocks.isNullOrEmpty())
        ) {
            // Native fidelity: thinking (signed) → text (prose) → tool_use, never XML-in-text.
            // The thinking payload rides the wire `thinking` field (NOT `text`); redacted rides `data`.
            msg.thinkingBlocks?.forEach { tb ->
                blocks += if (tb.redacted) {
                    ContentBlock(type = "redacted_thinking", redactedData = tb.thinking)
                } else {
                    ContentBlock(type = "thinking", thinking = tb.thinking, signature = tb.signature)
                }
            }
            if (!msg.content.isNullOrEmpty()) blocks += ContentBlock(type = "text", text = msg.content)
            msg.toolUseBlocks?.forEach { tu ->
                blocks += ContentBlock(
                    type = "tool_use", id = tu.id, name = tu.name,
                    input = Json.parseToJsonElement(tu.inputJson.ifBlank { "{}" }),
                )
            }
            return AnthropicMessage(role = "assistant", content = blocks)
        }
        // Legacy / non-native: today's behaviour (text + toolCalls→tool_use).
        if (!msg.content.isNullOrEmpty()) blocks += ContentBlock(type = "text", text = msg.content)
        msg.toolCalls?.forEach { tc ->
            blocks += ContentBlock(
                type = "tool_use",
                id = tc.id,
                name = tc.function.name,
                input = Json.parseToJsonElement(tc.function.arguments),
            )
        }
        return AnthropicMessage(role = "assistant", content = blocks)
    }

    private fun mapUserMessage(
        msg: ChatMessage,
        imageBytes: (String) -> Pair<String, String>?,
    ): AnthropicMessage {
        val blocks = mutableListOf<ContentBlock>()
        if (msg.parts != null) {
            msg.parts.forEach { part ->
                when (part) {
                    is ContentPart.Text -> blocks += ContentBlock(type = "text", text = part.text)
                    is ContentPart.Image -> {
                        val resolved = imageBytes(part.sha256)
                        if (resolved != null) {
                            blocks += ContentBlock(
                                type = "image",
                                source = ImageSource(mediaType = resolved.first, data = resolved.second),
                            )
                        }
                    }
                }
            }
        } else if (!msg.content.isNullOrEmpty()) {
            blocks += ContentBlock(type = "text", text = msg.content)
        }
        return AnthropicMessage(role = msg.role, content = blocks)
    }

    private fun mapInputSchema(params: FunctionParameters): InputSchema = InputSchema(
        type = params.type,
        properties = params.properties.mapValues { (_, prop) -> mapProperty(prop) },
        required = params.required,
    )

    private fun mapProperty(prop: ParameterProperty): InputSchemaProperty = InputSchemaProperty(
        type = prop.type,
        description = prop.description,
        enumValues = prop.enumValues,
        items = prop.items?.let { mapProperty(it) },
    )
}
