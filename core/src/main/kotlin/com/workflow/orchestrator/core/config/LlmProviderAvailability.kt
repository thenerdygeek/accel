package com.workflow.orchestrator.core.config

import com.intellij.openapi.extensions.ExtensionPointName
import com.workflow.orchestrator.core.api.InternalApi

@InternalApi
interface LlmProviderAvailability {
    /** True when this extension grants access to the Sourcegraph LLM provider. */
    fun grantsSourcegraph(): Boolean

    companion object {
        val EP_NAME: ExtensionPointName<LlmProviderAvailability> =
            ExtensionPointName.create("com.workflow.orchestrator.llmProviderAvailability")

        /**
         * OR-of-grants: Sourcegraph is available iff ANY registered extension grants it.
         * Deliberately NOT lowest-order-wins — a capability grant must not be flippable
         * by a mis-ordered third impl. A ships no grantor, so A-alone == false.
         */
        fun isSourcegraphAvailable(): Boolean =
            runCatching { anyGrants(EP_NAME.extensionList) }.getOrDefault(false)

        internal fun anyGrants(providers: List<LlmProviderAvailability>): Boolean =
            providers.any { it.grantsSourcegraph() }
    }
}
