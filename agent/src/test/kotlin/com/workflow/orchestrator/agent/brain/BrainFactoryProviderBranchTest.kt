package com.workflow.orchestrator.agent.brain

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Source-text contract for [BrainFactory.create] after the WS-1 T3 collapse.
 *
 * Pre-T3 this file pinned the two INLINE per-provider construction branches. T3 deleted them:
 * `create()` now resolves the provider via the `:core` `ProviderRegistry` and delegates brain
 * construction to that provider's factory, so the assertions here shifted from "the native branch
 * builds AnthropicDirectBrain" to "create() is a thin resolver that threads the live `:agent`-side
 * values into a `ChatBrainContext` and delegates". The behavioral construction is now pinned in
 * `:core` (`ProviderChatBrainParityTest`); the provider-selection equivalence in the `:agent`
 * `ProviderEquivalencePinTest`.
 *
 * Full behavioral tests (`assertIs<...>`) still require IntelliJ platform services
 * ([AgentSettings.getInstance]/`ConnectionSettings.getInstance`/`CredentialStore`) unavailable in a
 * headless unit test — a second `BasePlatformTestCase` in this JVM collides with the existing
 * `EditFilePersistenceFixtureTest` on the "Indexing timeout" (issue #51). These source-text contracts
 * plus the `:core` parity/equivalence pins provide meaningful coverage without the platform.
 */
class BrainFactoryProviderBranchTest {

    private val src: String by lazy {
        File("src/main/kotlin/com/workflow/orchestrator/agent/brain/BrainFactory.kt").readText()
    }

    @Test
    fun `create resolves the provider via the core ProviderRegistry`() {
        assertTrue(
            src.contains("ProviderRegistry.configured("),
            "create() must resolve the effective provider through ProviderRegistry.configured(...)",
        )
    }

    @Test
    fun `create delegates brain construction to the provider factory — no inline concrete brains`() {
        assertTrue(
            src.contains("provider.createChatBrain("),
            "create() must delegate construction to the resolved provider's createChatBrain",
        )
        assertFalse(
            src.contains("AnthropicDirectBrain("),
            "create() must NOT construct AnthropicDirectBrain inline — it lives in AnthropicProviderFactory now",
        )
        assertFalse(
            src.contains("OpenAiCompatBrain("),
            "create() must NOT construct OpenAiCompatBrain inline — it lives in SourcegraphProviderFactory now",
        )
    }

    @Test
    fun `create threads the live session AttachmentReader into the ChatBrainContext`() {
        assertTrue(
            src.contains("attachmentAccess()?.store") && src.contains("AttachmentReader.NONE"),
            "create() must thread the session store (implements AttachmentReader) with a NONE text-only fallback",
        )
    }

    @Test
    fun `create threads the live thinking and effort toggles`() {
        assertTrue(
            src.contains("anthropicThinkingEnabled"),
            "create() must thread the live anthropicThinkingEnabled toggle into the ChatBrainContext",
        )
        assertTrue(
            src.contains("anthropicEffort"),
            "create() must thread the live anthropicEffort level into the ChatBrainContext",
        )
    }

    @Test
    fun `create gates the api-debug dir on writeApiDebugDumps`() {
        assertTrue(
            src.contains("writeApiDebugDumps"),
            "create() must gate the native-path api-debug dir on writeApiDebugDumps (the :agent-side setting)",
        )
    }

    @Test
    fun `create maps both provider saved-model settings for the single savedModel field`() {
        assertTrue(
            src.contains("state.anthropicModel"),
            "create() must map anthropicModel → savedModel for the native provider",
        )
        assertTrue(
            src.contains("state.sourcegraphChatModel"),
            "create() must map sourcegraphChatModel → savedModel for the Sourcegraph provider",
        )
    }

    @Test
    fun `create fires the fallback notice only on a genuine known-id coercion`() {
        assertTrue(
            src.contains("ProviderFallbackNotifier.notifyOnce"),
            "create() must still fire the once-per-session fallback notice",
        )
        assertTrue(
            src.contains("ProviderRegistry.coercedKnownProvider("),
            "the notice must gate on ProviderRegistry.coercedKnownProvider(...) — a KNOWN registered id " +
                "coerced away — so an unknown/unregistered persisted id (a future \"openai\") never " +
                "false-fires (WS-2 T2; spec §6.1)",
        )
    }

    @Test
    fun `BrainFactory still accepts the attachmentAccess and sessionDebugDir provider lambdas`() {
        assertTrue(
            src.contains("attachmentAccess"),
            "BrainFactory must keep the attachmentAccess provider lambda for the session store",
        )
        assertTrue(
            src.contains("sessionDebugDir"),
            "BrainFactory must keep the sessionDebugDir provider lambda for the api-debug dir",
        )
    }
}
