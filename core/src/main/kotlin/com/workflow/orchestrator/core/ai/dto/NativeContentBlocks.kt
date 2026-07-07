package com.workflow.orchestrator.core.ai.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Structured native-Anthropic content blocks carried additively on [ChatMessage] (Phase 4b-B, B2).
 * These are in-memory carriers that are never themselves serialized to disk: they FEED persistence
 * via AgentLoop.buildApiContentBlocks, which converts them into the ApiMessage ContentBlocks that
 * ARE written to disk. Populated only on the native pipeline (protocol="native"); always null on the
 * Sourcegraph path so SG wire byte-identity holds.
 */
@Serializable
data class NativeToolUseBlock(
    val id: String,
    val name: String,
    @SerialName("input_json") val inputJson: String,
)

@Serializable
data class NativeToolResultBlock(
    @SerialName("tool_use_id") val toolUseId: String,
    val content: String,
    @SerialName("is_error") val isError: Boolean = false,
)

@Serializable
data class NativeThinkingBlock(
    val thinking: String,
    val signature: String? = null,
    val redacted: Boolean = false,
)
