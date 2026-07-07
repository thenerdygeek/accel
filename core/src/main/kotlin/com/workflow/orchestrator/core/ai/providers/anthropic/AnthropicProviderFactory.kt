package com.workflow.orchestrator.core.ai.providers.anthropic

import com.workflow.orchestrator.core.ai.AnthropicModelCatalog
import com.workflow.orchestrator.core.ai.AnthropicModelCatalogService
import com.workflow.orchestrator.core.ai.LlmBrain
import com.workflow.orchestrator.core.ai.ModelCatalogService
import com.workflow.orchestrator.core.ai.anthropic.AnthropicHttpClient
import com.workflow.orchestrator.core.ai.anthropic.AnthropicHttpTransport
import com.workflow.orchestrator.core.ai.anthropic.AnthropicTextBrain
import com.workflow.orchestrator.core.ai.dto.ModelInfo
import com.workflow.orchestrator.core.ai.protocol.AnthropicNativeProtocol
import com.workflow.orchestrator.core.ai.protocol.ToolProtocol
import com.workflow.orchestrator.core.ai.providers.ChatBrainContext
import com.workflow.orchestrator.core.ai.providers.LlmProviderFactory
import com.workflow.orchestrator.core.ai.providers.ProviderCapabilities
import com.workflow.orchestrator.core.ai.providers.StreamShape
import com.workflow.orchestrator.core.ai.providers.TextBrainContext
import com.workflow.orchestrator.core.auth.CredentialStore
import com.workflow.orchestrator.core.branding.ProductName
import com.workflow.orchestrator.core.model.ServiceType
import com.workflow.orchestrator.core.settings.ConnectionSettings

/**
 * The native Anthropic (structured `tool_use` + thinking) provider — owns the Anthropic chat/text
 * brain construction behind [LlmProviderFactory] (WS-1 T2 hard gate; spec §4.2/§4.3).
 *
 * **Chat path wired (WS-1 T3):** `BrainFactory.create()` now resolves this factory via
 * `ProviderRegistry` and delegates to [createChatBrain] — the native construction moved OUT of
 * `BrainFactory` into here. [createChatBrain] threads the live session [ChatBrainContext] values
 * (attachment reader + thinking/effort + api-debug dir) into [AnthropicDirectBrain] via the pure
 * [assembleChatBrain] seam. **Text path wired (WS-1 T4):** [createTextBrain] absorbs the former
 * `LlmBrainFactory.anthropicTextBrain()` body; `LlmBrainFactory` now delegates to it via
 * `ProviderRegistry.availableForText(...)`.
 */
object AnthropicProviderFactory : LlmProviderFactory {

    override val id: String = "anthropic"
    override val order: Int = 1

    override val isNative: Boolean = true

    override val capabilities: ProviderCapabilities = ProviderCapabilities(
        nativeToolCalling = true, // structured tools:[] / tool_use (spec §5.2)
        thinking = true,
        streamingShape = StreamShape.SSE_ANTHROPIC,
        vision = true,
    )

    override fun toolProtocol(): ToolProtocol = AnthropicNativeProtocol()

    /** Static, network-free catalog (no `GET /.api/llm/models`) — always available. */
    override fun modelCatalog(): ModelCatalogService = AnthropicModelCatalogService()

    /** The static bundled catalog (WS-2 T3) — same ids/order as `AnthropicModelCatalog.MODELS`. */
    override fun listModels(): List<ModelInfo> = AnthropicModelCatalog.MODELS.map { ModelInfo(id = it.id) }

    /**
     * Offline fail-fast probe host — the Anthropic API base URL (default non-blank).
     * Trailing-slash trimmed to match the pre-WS-1-T5 inline `AgentService` site byte-for-byte
     * (a user-entered `anthropicApiUrl` with a trailing `/` must probe identically either way).
     */
    override fun probeUrl(): String? =
        ConnectionSettings.getInstance().state.anthropicApiUrl.trimEnd('/').ifBlank { null }

    /** Ordered model ids for L2 tier-escalation (Opus → Sonnet, never Haiku). */
    override fun fallbackChain(): List<String> = AnthropicModelCatalog.fallbackChain()

    /** Sonnet-floor sub-agent default (WS-1 T7) — never Haiku, regardless of the orchestrator's tier. */
    override fun defaultSubagentModel(): String = AnthropicModelCatalog.defaultSubagentModel()

    /**
     * Native Anthropic needs only an API key; the base URL carries a default. Blank-checked (not
     * bare [CredentialStore.hasToken]) to match the old `LlmBrainFactory.anthropicConfigured()`
     * gate byte-for-byte: a stored-but-blank token must read as "not configured", exactly like the
     * `createChatBrain`/`createTextBrain` key reads below (`?.takeIf { it.isNotBlank() }`).
     */
    override fun isAvailable(): Boolean = !CredentialStore().getToken(ServiceType.ANTHROPIC).isNullOrBlank()

    override suspend fun createChatBrain(ctx: ChatBrainContext): LlmBrain {
        val modelId = resolveChatModelId(ctx)
        val apiKey = CredentialStore().getToken(ServiceType.ANTHROPIC)?.takeIf { it.isNotBlank() }
            ?: error("No Anthropic API key configured. Add one in Settings > ${ProductName.DISPLAY} > Agent.")
        val baseUrl = ConnectionSettings.getInstance().state.anthropicApiUrl
        // Debug dumps land in the pre-resolved, gated api-debug/ dir (null when off); mirrors the
        // old BrainFactory native branch exactly (BrainFactory owns the writeApiDebugDumps gate).
        val http = AnthropicHttpClient(baseUrl = baseUrl, apiKey = apiKey, debugDir = ctx.apiDebugDir)
        return assembleChatBrain(modelId, http, ctx)
    }

    /**
     * Pure model precedence (no I/O): caller override > saved `anthropicModel` (threaded as
     * [ChatBrainContext.savedModel]) > catalog default. Mirrors the old `BrainFactory.create()`
     * inline native branch byte-for-byte. Pinned by `ProviderChatBrainParityTest` (WS-1 T3).
     */
    internal fun resolveChatModelId(ctx: ChatBrainContext): String =
        ctx.modelOverride?.takeIf { it.isNotBlank() }
            ?: ctx.savedModel?.takeIf { it.isNotBlank() }
            ?: AnthropicModelCatalog.defaultModel()

    /**
     * Pure brain assembly (no platform I/O) — threads the LIVE [ctx] values into the native brain:
     * the session's real [ChatBrainContext.attachmentReader] (image hydration) and the user's actual
     * [ChatBrainContext.thinkingEnabled]/[ChatBrainContext.effort] toggles, exactly as they reached
     * the old inline native-branch construction. Extracted from [createChatBrain] so the
     * createChatBrain↔inline-branch parity pin (WS-1 T3, `ProviderChatBrainParityTest`) can exercise
     * it headlessly (a real [AnthropicHttpClient] touches the IDE proxy/trust at construction, so the
     * pin injects a fake [AnthropicHttpTransport] here rather than driving the full platform path).
     */
    internal fun assembleChatBrain(
        modelId: String,
        http: AnthropicHttpTransport,
        ctx: ChatBrainContext,
    ): AnthropicDirectBrain = AnthropicDirectBrain(
        modelId = modelId,
        http = http,
        attachmentReader = ctx.attachmentReader,
        thinkingEnabled = ctx.thinkingEnabled,
        effort = ctx.effort,
        toolNameSet = ctx.toolNames(),
        paramNameSet = ctx.paramNames(),
    )

    override suspend fun createTextBrain(ctx: TextBrainContext): LlmBrain {
        // ctx.purpose is intentionally ignored — the old anthropicTextBrain() used the same
        // sonnet-floor subagent model for GENERAL/TEXT_GENERATION/SANITIZATION alike; only the
        // Sourcegraph factory tiers its model choice by purpose.
        val state = ConnectionSettings.getInstance().state
        val apiKey = CredentialStore().getToken(ServiceType.ANTHROPIC)?.takeIf { it.isNotBlank() }
            ?: error("No Anthropic API key configured. Add one in Settings > ${ProductName.DISPLAY} > Agent.")
        return AnthropicTextBrain(
            modelId = AnthropicModelCatalog.defaultSubagentModel(), // sonnet floor — never haiku
            transport = AnthropicHttpClient(baseUrl = state.anthropicApiUrl, apiKey = apiKey),
        )
    }
}
