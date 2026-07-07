package com.workflow.orchestrator.core.ai.providers

import com.intellij.openapi.project.Project
import com.workflow.orchestrator.core.ai.LlmBrain
import com.workflow.orchestrator.core.ai.ModelCatalogService
import com.workflow.orchestrator.core.ai.dto.ModelInfo
import com.workflow.orchestrator.core.ai.protocol.ToolProtocol
import com.workflow.orchestrator.core.ai.providers.anthropic.AnthropicProviderFactory
import com.workflow.orchestrator.core.api.InternalApi
import com.workflow.orchestrator.core.services.AttachmentReader
import java.io.File

/**
 * Streaming/wire shape a provider's SSE transport speaks. Orthogonal to [ToolProtocol] (the
 * tool-calling PARADIGM) — this is frame shape only (spec §5.1).
 */
enum class StreamShape { SSE_OPENAI, SSE_ANTHROPIC }

/**
 * Declared capability flags a provider exposes so the engine branches on DECLARATIONS, never
 * provider-name string compares (spec §5.1 — the WS-2 capability matrix). WS-1 defines the shape;
 * nothing branches on it yet.
 */
data class ProviderCapabilities(
    val nativeToolCalling: Boolean,
    val thinking: Boolean,
    val streamingShape: StreamShape,
    val vision: Boolean,
)

/**
 * Everything [LlmProviderFactory.createChatBrain] needs to build the agent-loop chat brain.
 * [modelOverride]/[savedModel] are the caller-supplied model-selection precedence inputs — read
 * from `:agent`'s `AgentSettings`, which `:core` cannot see, so the `:agent` caller resolves them
 * and passes the values down rather than the factory reaching for them itself.
 */
data class ChatBrainContext(
    val project: Project,
    val modelOverride: String?,
    val savedModel: String?,
    val toolNames: () -> Set<String>,
    val paramNames: () -> Set<String>,
    /**
     * Live session image reader for the native Anthropic path (WS-1 T3). The `:agent` caller passes
     * the active session's `AttachmentStore` (which implements [AttachmentReader]) — the exact seam
     * `BrainFactory` used to pass as `access.store`; [AttachmentReader.NONE] when no session store is
     * in scope (text-only, identical to the old temp-store safety net). The Sourcegraph path ignores
     * it (images route through `BrainRouter` there). Defaults match the native brain's own defaults so
     * seam-beside construction and tests stay valid.
     */
    val attachmentReader: AttachmentReader = AttachmentReader.NONE,
    /** Live extended-thinking toggle (native path) — re-read per request; SG ignores it (WS-1 T3). */
    val thinkingEnabled: () -> Boolean = { true },
    /** Live thinking-effort level (native path) — re-read per request; SG ignores it (WS-1 T3). */
    val effort: () -> String = { "high" },
    /**
     * The `api-debug/` dump directory for native-path request dumps when `writeApiDebugDumps` is on;
     * null otherwise (the `:agent` caller pre-resolves + gates it). SG ignores it (WS-1 T3).
     */
    val apiDebugDir: File? = null,
)

/**
 * Model-tier selection for the non-agent AI-text path (WS-1 T4) — hoisted from the three
 * `LlmBrainFactory` entry points (`create`/`createForTextGeneration`/`createForSanitization`).
 * Each provider's [LlmProviderFactory.createTextBrain] maps [GENERAL]/[TEXT_GENERATION]/
 * [SANITIZATION] to its own tier (e.g. Sourcegraph picks Sonnet-non-thinking for
 * [TEXT_GENERATION] and Haiku-first for [SANITIZATION]); Anthropic's text brain ignores the
 * purpose (sonnet-floor subagent model for all three, matching the old `anthropicTextBrain()`).
 */
enum class TextPurpose { GENERAL, TEXT_GENERATION, SANITIZATION }

/** Everything [LlmProviderFactory.createTextBrain] needs for the non-agent AI-text callers. */
data class TextBrainContext(
    val project: Project,
    val purpose: TextPurpose = TextPurpose.GENERAL,
)

/**
 * One internal provider implementation (Cline-style `buildApiHandler` shape) — plain Kotlin, no
 * `ExtensionPointName`. A fork adds/removes a provider by editing [ProviderRegistry.all] directly.
 *
 * `@InternalApi`, not the stable fork-facing surface: the contract is still settling across
 * WS-1/WS-2/WS-3.
 *
 * Spec: `docs/superpowers/specs/2026-07-07-provider-architecture-hardening.md` §4.1.
 */
@InternalApi
interface LlmProviderFactory {

    /** Stable id matching `AgentSettings.llmProvider` values ("sourcegraph" | "anthropic" | "openai"). */
    val id: String

    /** Registry/UI iteration order (lower first) — e.g. the settings dropdown (WS-1 T8). */
    val order: Int

    /** Declared capability flags (WS-2 consumes these; WS-1 only carries the shape). */
    val capabilities: ProviderCapabilities

    /**
     * True for the native-Anthropic structured (`tool_use` + thinking) path; false for the
     * XML-in-content Sourcegraph path. Mirrored the legacy `AgentService.isNativeAnthropicProvider()`
     * during the WS-1/WS-2 strangler window (a T3 equivalence pin asserted `configured().isNative`
     * agreed with it across the full `setting × grant` matrix); that def and pin are deleted in
     * WS-2 T5 — this capability is now the sole source of truth.
     */
    val isNative: Boolean

    /** Tool-calling paradigm this provider speaks — XML-in-content vs native function-calling. */
    fun toolProtocol(): ToolProtocol

    /** Model catalog backing the in-chat picker + context-window lookups; null if unconfigured. */
    fun modelCatalog(): ModelCatalogService?

    /**
     * Enumerates this provider's models for the in-chat picker / system-prompt model listing
     * (WS-2 T3) — replaces the direct `AnthropicModelCatalog.MODELS` enumeration the three former
     * call sites used. Anthropic's is the static bundled catalog (bare ids, no network); Sourcegraph's
     * is the dynamic catalog last fetched into [com.workflow.orchestrator.core.ai.ModelCache]
     * (`ModelCache.getCached()`, unchanged semantics — populated by the picker's own live
     * `GET /.api/llm/models` fetch, not by this call).
     */
    fun listModels(): List<ModelInfo>

    /** Offline fail-fast probe host for this provider, or null if unconfigured. */
    fun probeUrl(): String?

    /** Ordered model ids for L2 tier-escalation fallback. */
    fun fallbackChain(): List<String>

    /**
     * Sub-agent default model id (bare id, e.g. `"claude-sonnet-4-6"`) for providers whose catalog
     * fixes one sonnet-floor tier for sub-agents regardless of the orchestrator's active model
     * (never Haiku — matches the legacy inline `AnthropicModelCatalog.defaultSubagentModel()` call,
     * WS-1 T7). Null for providers with no such fixed default — the `:agent` caller (`SpawnAgentTool`)
     * falls back to `ModelCache.pickSonnetNonThinking` at the call site instead (Sourcegraph).
     */
    fun defaultSubagentModel(): String?

    /** Credentials (+ any provider-specific grant) present — gates [ProviderRegistry.available]. */
    fun isAvailable(): Boolean

    /** Construct the agent-loop chat brain. Replaces `BrainFactory`'s per-provider branches (WS-1 T3). */
    suspend fun createChatBrain(ctx: ChatBrainContext): LlmBrain

    /** Construct the non-agent AI-text brain. Replaces `LlmBrainFactory`'s per-provider branches (WS-1 T4). */
    suspend fun createTextBrain(ctx: TextBrainContext): LlmBrain
}

/** The always-registered, grant-free provider every coercion path resolves to as its default. */
private const val DEFAULT_PROVIDER_ID = "anthropic"

/** The sole provider whose availability is gated behind an external grant (Plugin-B only). */
private const val GRANT_GATED_PROVIDER_ID = "sourcegraph"

/**
 * Pure coercion over the KNOWN-id set (the ids in [all]). Generalized past the old two-literal
 * `sourcegraph`/`anthropic` rule so a THIRD registered provider id is structurally valid — the WS-2
 * T2 / WS-3 join point:
 *  - a [configuredId] that matches a REGISTERED factory resolves to it with NO coercion — EXCEPT the
 *    grant-gated [GRANT_GATED_PROVIDER_ID] (Sourcegraph), which additionally needs [sourcegraphGranted];
 *    an ungranted Sourcegraph coerces to the default (Sourcegraph is the only provider that requires
 *    an external grant — a future OpenAI is `nativeToolCalling=true` but needs no grant);
 *  - an unknown/unregistered id (blank, null, or a persisted id whose factory is not registered here —
 *    e.g. a future `"openai"` before WS-3-beta wires it) resolves to a DETERMINISTIC default:
 *    [DEFAULT_PROVIDER_ID] if registered, else the first entry. Never [List.last] (that would flip the
 *    default to whatever a fork appended last — the T8 unmatched-fallback latent bug) and never a
 *    false Sourcegraph/Anthropic flip.
 *
 * Zero behavior change for the two shipped ids: Sourcegraph-and-granted → Sourcegraph; everything
 * else (explicit "anthropic", stale ungranted "sourcegraph", blank/null/unknown) → Anthropic —
 * byte-identical to the old `if (configured == "sourcegraph" && granted) … else "anthropic"` rule,
 * pinned so by [ProviderRegistry] + the `:agent` `ProviderEquivalencePinTest`.
 *
 * Extracted as a standalone function — rather than inlined into [ProviderRegistry.configured] — so it
 * is unit-testable against fake [LlmProviderFactory] instances (including a synthetic third id)
 * without touching any live IntelliJ service, mirroring [SourcegraphProviderFactory.resolveModel]'s
 * pure-function shape.
 */
internal fun resolveConfiguredFactory(
    all: List<LlmProviderFactory>,
    configuredId: String?,
    sourcegraphGranted: Boolean,
): LlmProviderFactory {
    val default = all.firstOrNull { it.id == DEFAULT_PROVIDER_ID } ?: all.first()
    val match = all.firstOrNull { it.id == configuredId } ?: return default
    if (match.id == GRANT_GATED_PROVIDER_ID && !sourcegraphGranted) return default
    return match
}

/**
 * True when [configuredId] names a REGISTERED provider that nonetheless resolved to a DIFFERENT one
 * via [resolveConfiguredFactory] — a genuine coercion of a real provider choice (today: Sourcegraph
 * configured but its grant is absent → the default). This is the ONLY case the user-facing "provider
 * fell back" notice should fire for.
 *
 * An unknown/unregistered persisted id (blank, null, or a future `"openai"` before its factory is
 * registered) ALSO resolves to the default, but SILENTLY: it is a forward-compat artefact, not a
 * provider the user actively selected in THIS install, so it must NOT raise the notice — resolving
 * the T3-m2 latent false-positive / the T8 unmatched-fallback. A registered id that resolves to
 * itself (no coercion) is also false.
 *
 * Pure `id`-only reads (mirrors [resolveConfiguredFactory]); unit-testable against fakes, incl. a
 * synthetic third id.
 */
internal fun isKnownProviderCoerced(
    all: List<LlmProviderFactory>,
    configuredId: String?,
    sourcegraphGranted: Boolean,
): Boolean =
    all.any { it.id == configuredId } &&
        resolveConfiguredFactory(all, configuredId, sourcegraphGranted).id != configuredId

/**
 * Pure availability selection for the non-agent AI-text path (WS-1 T4) — hoists the deleted
 * `LlmBrainFactory.selectLlmBackend` truth table (`core/ai/LlmBrainFactory.kt:22-30`, pre-T4).
 * Extracted as a standalone function (mirroring [resolveConfiguredFactory]) so it is unit-testable
 * against fake [LlmProviderFactory] instances — [ProviderRegistry.availableForText] calls
 * [LlmProviderFactory.isAvailable] on the REAL registered singletons, which reach into live
 * IntelliJ platform services (`ConnectionSettings`, `CredentialStore`) unavailable in a headless
 * pure-JUnit5 test. Sourcegraph (`"sourcegraph"`) is selected only when [sourcegraphGranted] AND
 * available; any other provider needs only [LlmProviderFactory.isAvailable]; first match by
 * [LlmProviderFactory.order] wins; `null` when none are available.
 */
internal fun resolveAvailableForText(
    all: List<LlmProviderFactory>,
    sourcegraphGranted: Boolean,
): LlmProviderFactory? = all.sortedBy { it.order }.firstOrNull { factory ->
    (factory.id != "sourcegraph" || sourcegraphGranted) && factory.isAvailable()
}

/**
 * Plain internal registry (Cline-style `buildApiHandler` dispatch) — NOT an `ExtensionPointName`.
 * A fork edits [all] directly to add/remove a provider (spec §4.1/§9 DECISION-NEEDED #4).
 *
 * **First production caller landed in WS-1 T3:** `BrainFactory.create()` now resolves the chat brain
 * via [configured] and delegates construction to the chosen factory. `LlmBrainFactory` (T4) and every
 * `isNativeAnthropicProvider()` site migrated onto [configured]/[available] across WS-1/WS-2, and the
 * now-unreferenced def (plus its equivalence pin) was deleted in WS-2 T5. [all] carries BOTH
 * providers as of WS-1 T2: `AnthropicProviderFactory` became registrable
 * once `AnthropicDirectBrain` was made `:core`-constructible via the `AttachmentReader` hard gate
 * (spec §4.2/§4.3).
 */
object ProviderRegistry {

    /**
     * Registered providers, in the fork-edited `listOf(...)` — the single edit point (spec §9
     * DECISION-NEEDED #4: not frozen at WS-1, WS-3 appends `OpenAiProviderFactory`, a fork appends
     * its own). Public (WS-1 T8) so `:agent`'s settings dropdown enumerates registered providers
     * directly instead of a hardcoded id list; iterate sorted by [LlmProviderFactory.order] for
     * UI display.
     */
    val all: List<LlmProviderFactory> = listOf(SourcegraphProviderFactory, AnthropicProviderFactory)

    /**
     * CAPABILITY resolution — the coerced-configured provider; NON-NULL. Answerable with no
     * credentials (resume/probe/catalog/model-list read this, never [available]). [configuredId]
     * is the persisted `AgentSettings.llmProvider` value and [sourcegraphGranted] is
     * `LlmProviderAvailability.isSourcegraphAvailable()` — both read by the `:agent` caller and
     * passed in, since `:core` cannot see `:agent`'s settings class.
     */
    fun configured(configuredId: String?, sourcegraphGranted: Boolean): LlmProviderFactory =
        resolveConfiguredFactory(all, configuredId, sourcegraphGranted)

    /**
     * True when the persisted [configuredId] names a REGISTERED provider that [configured] coerced to
     * a different one (today: the grant-gated Sourcegraph-without-grant case) — the SOLE trigger for
     * the user-facing fallback notice. Unknown/unregistered ids resolve to the default SILENTLY (see
     * [isKnownProviderCoerced]), so a forward-compat persisted id (e.g. `"openai"` before WS-3-beta
     * registers its factory) never false-fires the notice. Pure `id`-only reads — answerable with no
     * credentials, same as [configured].
     */
    fun coercedKnownProvider(configuredId: String?, sourcegraphGranted: Boolean): Boolean =
        isKnownProviderCoerced(all, configuredId, sourcegraphGranted)

    /** AVAILABILITY resolution — the configured provider iff [LlmProviderFactory.isAvailable]; else null. */
    fun available(configuredId: String?, sourcegraphGranted: Boolean): LlmProviderFactory? =
        configured(configuredId, sourcegraphGranted).takeIf { it.isAvailable() }

    /**
     * AVAILABILITY resolution for the non-agent AI-text path (`LlmBrainFactory`, WS-1 T4) — see
     * [resolveAvailableForText] for the selection rule. Unlike [configured]/[available] (the
     * agent-chat path, gated by the PERSISTED `AgentSettings.llmProvider` setting `:core` cannot
     * read), this is availability-only and deliberately INDEPENDENT of that setting (spec §4 A3).
     */
    fun availableForText(sourcegraphGranted: Boolean): LlmProviderFactory? =
        resolveAvailableForText(all, sourcegraphGranted)
}
