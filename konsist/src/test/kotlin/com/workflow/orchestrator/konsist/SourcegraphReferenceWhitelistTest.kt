package com.workflow.orchestrator.konsist

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * D3 removal inventory (spec §2/§4 A2): the definitive list of production files coupled
 * to Sourcegraph. Adding "Sourcegraph" to a NEW file fails this test — new couplings are
 * a design smell, not a formality (extend the gate instead). When SG support ends, this
 * whitelist IS the demolition list.
 */
class SourcegraphReferenceWhitelistTest {
    private val whitelist = setOf(
        // WS-1 T2 (the first WS-1 task to gate :konsist:test) added four already-present but
        // never-whitelisted SG couplings — none introduced by T2:
        //  - ApiMessage.kt, NativeContentBlocks.kt: comment-only SG-down-convert / SG-wire-byte-identity
        //    references, latently unwhitelisted since the Phase 4b-B native-fidelity commits.
        //  - LlmProviderFactory.kt, SourcegraphProviderFactory.kt: the provider seam's SG factory + the
        //    registry that names it (landed in WS-1 T1, whose gate did not run :konsist:test).
        // WS-1 T6 found one more of the same kind, pre-existing from T5 (whose gate also did not run
        // :konsist:test): AnthropicProviderFactory.kt's comment cross-referencing the sibling
        // Sourcegraph factory ("Sourcegraph factory tiers its model choice by purpose.").
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/providers/anthropic/AnthropicProviderFactory.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/AgentService.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/api/SourcegraphChatClient.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/brain/BrainFactory.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/brain/ProviderFallbackNotifier.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/loop/AgentLoop.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/loop/BrainRouter.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/loop/ContextManager.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/loop/TokenUsageEstimator.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/observability/HaikuPhraseGenerator.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/security/CredentialRedactor.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/session/ApiMessage.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/settings/AgentParentConfigurable.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/settings/AgentSettings.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/settings/LlmProviderSeeder.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/settings/LlmProviderSeedStartupActivity.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/tools/builtin/ProjectContextTool.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/tools/builtin/SpawnAgentTool.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/tools/builtin/ViewImageTool.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/tools/subagent/SubagentModels.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/ui/AgentController.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/ui/AgentTabProvider.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/ui/apidocs/OpenApiDocsAction.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/ui/ModelVersionOrdering.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/AiSettings.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/anthropic/AnthropicDtos.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/anthropic/ToolUseXmlSerializer.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/AnthropicModelCatalog.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/AnthropicModelCatalogService.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/BranchNameAiGenerator.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/CodyStreamSseParser.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/dto/ChatCompletionModels.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/dto/ClientConfigDto.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/dto/CompletionStreamDtos.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/dto/ContentPart.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/dto/ModelCatalogDtos.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/dto/ModelModels.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/dto/NativeContentBlocks.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/GatewayErrorDetector.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/LlmBrain.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/LlmBrainFactory.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/LlmProvider.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/MessageSanitizer.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/ModelCache.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/ModelCatalogService.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/OpenAiCompatBrain.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/prompts/CommitMessagePromptBuilder.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/prompts/PrDescriptionPromptBuilder.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/protocol/ToolProtocol.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/protocol/XmlToolProtocol.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/providers/LlmProviderFactory.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/providers/SourcegraphProviderFactory.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/SourcegraphBranchNameGenerator.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/SourcegraphChatClient.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/SourcegraphCompletionsStreamClient.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/SourcegraphTextGenerationService.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/TextGenerationService.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/auth/AuthTestService.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/auth/Credential.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/auth/DefaultAuthProvider.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/config/LlmProviderAvailability.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/http/HttpClientFactory.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/http/PreSanitizeDumper.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/http/PromptBodyRedactor.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/http/RawApiTraceInterceptor.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/model/ModelIdNormalizer.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/model/ServiceType.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/onboarding/SetupDialog.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/services/ToolResult.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/settings/ConnectionsConfigurable.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/settings/ConnectionStatusBanner.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/settings/PluginSettings.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/settings/WorkflowSettingsConfigurable.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/util/StringUtils.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/vcs/GenerateCommitMessageAction.kt",
        "pullrequest/src/main/kotlin/com/workflow/orchestrator/pullrequest/service/PrDescriptionGenerator.kt",
        "pullrequest/src/main/kotlin/com/workflow/orchestrator/pullrequest/ui/PrDetailPanel.kt",
    )

    private val scannedRoots = listOf("core", "agent", "jira", "bamboo", "sonar", "pullrequest")

    private fun repoRoot(): File {
        var dir = File("").absoluteFile
        while (true) {
            if (File(dir, "settings.gradle.kts").exists()) return dir
            dir = dir.parentFile ?: error("repo root not found")
        }
    }

    private fun currentOffenders(): Set<String> {
        val root = repoRoot()
        return scannedRoots.flatMap { module ->
            File(root, "$module/src/main").walkTopDown()
                .filter { it.isFile && it.extension == "kt" && it.readText().contains("Sourcegraph") }
                .map { it.relativeTo(root).invariantSeparatorsPath }
                .toList()
        }.toSet()
    }

    @Test
    fun `no NEW production file references Sourcegraph`() {
        val newcomers = currentOffenders() - whitelist
        assertTrue(
            newcomers.isEmpty(),
            "New Sourcegraph couplings (route through LlmProviderAvailability/LlmBrainFactory " +
                "instead, or justify a whitelist addition in review): $newcomers",
        )
    }

    @Test
    fun `whitelist has no dead entries`() {
        val dead = whitelist - currentOffenders()
        assertTrue(dead.isEmpty(), "Prune removed files from the whitelist: $dead")
    }
}
