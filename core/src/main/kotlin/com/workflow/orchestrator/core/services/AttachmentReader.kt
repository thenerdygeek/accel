package com.workflow.orchestrator.core.services

/**
 * Read sibling of [AttachmentSink]: the minimal contract a native provider brain uses to
 * hydrate image bytes out of the active agent session's content-addressed store WITHOUT a
 * compile-time dependency on `:agent`.
 *
 * `:agent`'s `AttachmentStore` implements this directly (it already exposes the two blocking
 * accessors these methods delegate to); `SessionAttachmentAccess.store` is the read seam the
 * `:agent` caller passes down. `core/ai/providers/anthropic/AnthropicDirectBrain` consumes ONLY
 * this interface — the seam that lets the native brain live in `:core` (WS-1 T2 hard gate). It is
 * the exact `:core → :agent` reversal that must not exist: severing the brain's lone
 * `SessionAttachmentAccess` import behind this interface preserves the one-way `:agent → :core`
 * layering documented in the project CLAUDE.md.
 *
 * Both methods are synchronous JDK file ops — the caller must already be off-EDT (the brain
 * resolves them inside a `Dispatchers.IO` request-mapping lambda).
 */
interface AttachmentReader {

    /** Raw bytes stored under [sha256], or null if no matching attachment exists in this session. */
    fun readBytes(sha256: String): ByteArray?

    /** On-disk extension for [sha256] (e.g. "png", "jpg"), or null if no matching file exists. */
    fun findExtension(sha256: String): String?

    companion object {
        /**
         * No-session reader — resolves nothing. The native brain degrades to text-only when no
         * session store is in scope (identical to the temp-store safety net documented in
         * `agent/brain/BrainFactory.create`: "image bytes will simply not resolve, which is
         * acceptable for text-only test scenarios").
         */
        val NONE: AttachmentReader = object : AttachmentReader {
            override fun readBytes(sha256: String): ByteArray? = null
            override fun findExtension(sha256: String): String? = null
        }
    }
}
