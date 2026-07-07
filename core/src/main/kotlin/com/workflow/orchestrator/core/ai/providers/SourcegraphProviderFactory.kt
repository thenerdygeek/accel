package com.workflow.orchestrator.core.ai.providers

import com.intellij.openapi.diagnostic.Logger
import com.workflow.orchestrator.core.ai.AiSettings
import com.workflow.orchestrator.core.ai.LlmBrain
import com.workflow.orchestrator.core.ai.LlmBrainFactory
import com.workflow.orchestrator.core.ai.ModelCache
import com.workflow.orchestrator.core.ai.ModelCatalogService
import com.workflow.orchestrator.core.ai.OpenAiCompatBrain
import com.workflow.orchestrator.core.ai.SourcegraphChatClient
import com.workflow.orchestrator.core.ai.dto.ModelInfo
import com.workflow.orchestrator.core.ai.protocol.ToolProtocol
import com.workflow.orchestrator.core.ai.protocol.XmlToolProtocol
import com.workflow.orchestrator.core.auth.CredentialStore
import com.workflow.orchestrator.core.branding.ProductName
import com.workflow.orchestrator.core.model.ServiceType
import com.workflow.orchestrator.core.settings.ConnectionSettings
import kotlinx.coroutines.CancellationException

/**
 * The Sourcegraph (XML-in-content) provider — owns the Sourcegraph chat/text brain construction
 * behind [LlmProviderFactory] (WS-1 T1; spec §4.1).
 *
 * **Chat path wired (WS-1 T3):** `BrainFactory.create()` resolves this factory via `ProviderRegistry`
 * and delegates to [createChatBrain] — the Sourcegraph construction moved OUT of `BrainFactory` into
 * here (the `resolveModel` precedence + factory fallback + the pure [assembleChatBrain] seam).
 * **Text path wired (WS-1 T4):** `LlmBrainFactory.create`/`createForTextGeneration`/
 * `createForSanitization` now delegate to `ProviderRegistry.availableForText(...)?.createTextBrain`;
 * [createTextBrain] here absorbs the three former Sourcegraph bodies, keyed on
 * [TextBrainContext.purpose].
 */
object SourcegraphProviderFactory : LlmProviderFactory {

    private val log = Logger.getInstance(SourcegraphProviderFactory::class.java)

    override val id: String = "sourcegraph"
    override val order: Int = 0

    override val isNative: Boolean = false

    override val capabilities: ProviderCapabilities = ProviderCapabilities(
        nativeToolCalling = false, // XML-in-content fallback (spec §5.2)
        thinking = false,
        streamingShape = StreamShape.SSE_OPENAI,
        vision = true,
    )

    override fun toolProtocol(): ToolProtocol = XmlToolProtocol()

    override fun modelCatalog(): ModelCatalogService? {
        val url = ConnectionSettings.getInstance().state.sourcegraphUrl.trimEnd('/')
        if (url.isBlank()) return null
        return ModelCatalogService(
            baseUrl = url,
            tokenProvider = { CredentialStore().getToken(ServiceType.SOURCEGRAPH) },
        )
    }

    /** The dynamic catalog last fetched by the picker (WS-2 T3) — unchanged `ModelCache` semantics. */
    override fun listModels(): List<ModelInfo> = ModelCache.getCached()

    override fun probeUrl(): String? =
        ConnectionSettings.getInstance().state.sourcegraphUrl.trimEnd('/').ifBlank { null }

    override fun fallbackChain(): List<String> = ModelCache.buildFallbackChain(ModelCache.getCached())

    /**
     * No fixed catalog default (WS-1 T7) — the Sourcegraph-formatted sub-agent tier is picked at the
     * `:agent` call site (`ModelCache.pickSonnetNonThinking`) from the live catalog, not a static id.
     */
    override fun defaultSubagentModel(): String? = null

    override fun isAvailable(): Boolean {
        val url = ConnectionSettings.getInstance().state.sourcegraphUrl
        return url.isNotBlank() && CredentialStore().hasToken(ServiceType.SOURCEGRAPH)
    }

    override suspend fun createChatBrain(ctx: ChatBrainContext): LlmBrain {
        val sgUrl = ConnectionSettings.getInstance().state.sourcegraphUrl.trimEnd('/')
        val credentialStore = CredentialStore()
        val tokenProvider = { credentialStore.getToken(ServiceType.SOURCEGRAPH) }

        if (sgUrl.isBlank()) {
            error("No Sourcegraph URL configured. Set one in Settings > AI & Advanced.")
        }

        val resolution = resolveModel(
            modelOverride = ctx.modelOverride,
            savedModel = ctx.savedModel,
            fetchBest = {
                val client = SourcegraphChatClient(baseUrl = sgUrl, tokenProvider = tokenProvider, model = "")
                val models = try {
                    ModelCache.getModels(client)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    log.warn("[ProviderRegistry][sourcegraph] Failed to fetch models: ${e.message}")
                    emptyList()
                }
                ModelCache.pickBest(models)?.id
            },
        )

        val modelId = when (resolution) {
            is ModelResolution.Use -> resolution.modelId
            ModelResolution.FactoryFallback -> {
                log.warn(
                    "[ProviderRegistry][sourcegraph] No models available and no model configured. " +
                        "Trying factory auto-resolution."
                )
                return try {
                    LlmBrainFactory.create(ctx.project)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    throw IllegalStateException(
                        "Cannot start agent: failed to fetch models from Sourcegraph ($sgUrl) " +
                            "and no model is configured in settings. " +
                            "Please check your Sourcegraph URL and token in Settings > AI & Advanced. " +
                            "Error: ${e.message}",
                        e,
                    )
                }
            }
        }

        return assembleChatBrain(sgUrl, tokenProvider, modelId, ctx)
    }

    /**
     * Pure brain assembly (no platform I/O) — threads the resolved [modelId] + [ctx] tool/param sets
     * into the SG chat brain. Extracted from [createChatBrain] so the createChatBrain↔inline-branch
     * parity pin (WS-1 T3, `ProviderChatBrainParityTest`) can exercise the construction headlessly
     * (`OpenAiCompatBrain` construction is platform-free), while [createChatBrain] keeps the
     * platform-coupled URL/token reads + the `resolveModel` precedence + the factory fallback.
     */
    internal fun assembleChatBrain(
        sgUrl: String,
        tokenProvider: () -> String?,
        modelId: String,
        ctx: ChatBrainContext,
    ): OpenAiCompatBrain = OpenAiCompatBrain(
        sourcegraphUrl = sgUrl,
        tokenProvider = tokenProvider,
        model = modelId,
        toolNameSet = ctx.toolNames(),
        paramNameSet = ctx.paramNames(),
    )

    /**
     * WS-1 T4: mirrors the three `LlmBrainFactory` Sourcegraph bodies (`create` /
     * `createForTextGeneration` / `createForSanitization`, pre-T4), keyed on [TextBrainContext.purpose]
     * instead of three separate public methods. [TextPurpose.TEXT_GENERATION] /
     * [TextPurpose.SANITIZATION] fall back to the [TextPurpose.GENERAL] resolution — identical to the
     * old bodies' `return create(project)` fallback (that recursive call always re-resolved to this
     * same Sourcegraph factory within one synchronous call, since nothing here changes the configured
     * provider mid-call).
     */
    override suspend fun createTextBrain(ctx: TextBrainContext): LlmBrain {
        val sgUrl = ConnectionSettings.getInstance().state.sourcegraphUrl.trimEnd('/')
        val credentialStore = CredentialStore()
        val tokenProvider = { credentialStore.getToken(ServiceType.SOURCEGRAPH) }

        val modelId = if (ctx.purpose == TextPurpose.GENERAL) {
            resolveGeneralTextModel(ctx, sgUrl, tokenProvider)
        } else {
            val pick = pickModelForPurpose(ctx.purpose, fetchModels(sgUrl, tokenProvider))
            if (pick != null) {
                log.info("[ProviderRegistry][sourcegraph] Using ${pick.id} for ${ctx.purpose}")
                pick.id
            } else {
                log.info(
                    "[ProviderRegistry][sourcegraph] No ${ctx.purpose} tier model available, " +
                        "falling back to configured model"
                )
                resolveGeneralTextModel(ctx, sgUrl, tokenProvider)
            }
        }

        return OpenAiCompatBrain(sourcegraphUrl = sgUrl, tokenProvider = tokenProvider, model = modelId)
    }

    private suspend fun fetchModels(sgUrl: String, tokenProvider: () -> String?) =
        ModelCache.getModels(SourcegraphChatClient(baseUrl = sgUrl, tokenProvider = tokenProvider, model = ""))

    /**
     * Pure per-purpose catalog tier pick (no I/O) — hoists the tier choices from the old
     * `LlmBrainFactory.createForTextGeneration`/`createForSanitization` bodies (WS-1 T4).
     * [TextPurpose.GENERAL] has no catalog tier (null) — the general path resolves via the user's
     * saved chat model, not the catalog (see [resolveGeneralTextModel]). Null from
     * [TextPurpose.TEXT_GENERATION]/[TextPurpose.SANITIZATION] means "no tier model in the catalog"
     * and the caller falls back to [resolveGeneralTextModel] — identical to the old bodies'
     * `return create(project)` fallback. Pinned directly by `SourcegraphTextModelTierTest` (fakes,
     * no platform I/O).
     */
    internal fun pickModelForPurpose(purpose: TextPurpose, models: List<ModelInfo>): ModelInfo? = when (purpose) {
        TextPurpose.GENERAL -> null
        TextPurpose.TEXT_GENERATION -> ModelCache.pickSonnetNonThinking(models)
        // Prefer Haiku, then non-thinking Sonnet, then pickCheapest — NOT the configured model:
        // it's typically the heavy Opus-thinking orchestrator model, whose latency + thinking
        // overhead blow the sanitizer's 60s budget (see LlmBrainFactory history).
        TextPurpose.SANITIZATION ->
            ModelCache.pickHaiku(models) ?: ModelCache.pickSonnetNonThinking(models) ?: ModelCache.pickCheapest(models)
    }

    /** The [TextPurpose.GENERAL] resolution: the user's saved chat model, else auto-pick-and-save. */
    private suspend fun resolveGeneralTextModel(
        ctx: TextBrainContext,
        sgUrl: String,
        tokenProvider: () -> String?,
    ): String {
        val aiSettings = AiSettings.getInstance(ctx.project)
        return aiSettings.state.sourcegraphChatModel ?: run {
            val best = ModelCache.pickBest(fetchModels(sgUrl, tokenProvider))
                ?: error(
                    "No models available from Sourcegraph. Check your connection and token in " +
                        "Settings > ${ProductName.DISPLAY} > General."
                )
            aiSettings.state.sourcegraphChatModel = best.id
            best.id
        }
    }

    /**
     * Outcome of [resolveModel]. Relocated from `agent/brain/BrainFactory.kt` (WS-1 T1 correction —
     * `:core` cannot reference `:agent`'s `BrainFactory`, so the single-sourced precedence pin
     * moves here; `agent/brain/BrainFactory.resolveModel` now delegates to this object). Logic is
     * byte-for-byte identical to the original.
     */
    sealed interface ModelResolution {
        data class Use(val modelId: String) : ModelResolution
        object FactoryFallback : ModelResolution
    }

    /**
     * Pure model-selection precedence (no I/O): caller override > saved user selection >
     * auto-picked best > factory fallback. [fetchBest] (the expensive `ModelCache` fetch +
     * pickBest, returning `best.id` or null) is invoked ONLY when neither an override nor a saved
     * selection resolves the model — preserving the 2026-05-06 fix that the user's saved chip
     * selection wins over `pickBest` (which prefers Opus-thinking → ~5x over-billing for a Sonnet
     * user). Pinned by `BrainModelResolutionTest` (relocated to `core/ai/providers`, WS-1 T1
     * correction).
     */
    suspend fun resolveModel(
        modelOverride: String?,
        savedModel: String?,
        fetchBest: suspend () -> String?,
    ): ModelResolution {
        if (!modelOverride.isNullOrBlank()) return ModelResolution.Use(modelOverride)
        if (!savedModel.isNullOrBlank()) return ModelResolution.Use(savedModel)
        val best = fetchBest()
        return if (best != null) ModelResolution.Use(best) else ModelResolution.FactoryFallback
    }
}
