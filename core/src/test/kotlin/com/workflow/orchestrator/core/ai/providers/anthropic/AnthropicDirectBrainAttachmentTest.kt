package com.workflow.orchestrator.core.ai.providers.anthropic

import com.workflow.orchestrator.core.ai.anthropic.AnthropicHttpTransport
import com.workflow.orchestrator.core.ai.anthropic.AnthropicRequest
import com.workflow.orchestrator.core.ai.dto.ChatMessage
import com.workflow.orchestrator.core.ai.dto.ContentPart
import com.workflow.orchestrator.core.model.ApiResult
import com.workflow.orchestrator.core.services.AttachmentReader
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.Base64

/**
 * WS-1 T2 hard-gate pin: image hydration on the relocated [AnthropicDirectBrain] resolves through
 * the `:core` [AttachmentReader] seam byte-identically to the pre-move
 * `SessionAttachmentAccess.store.readBlocking` / `findExtensionForBlocking` path.
 *
 * A fake [AttachmentReader] returns known bytes + extension for one sha256; a mock transport
 * captures the built [AnthropicRequest]. The test asserts the image content block carries the exact
 * `Base64(knownBytes)` and the extension-derived media type, and that an unresolved sha256 is
 * skipped (never a partial/garbled block) — the same graceful-miss contract as the old path.
 */
class AnthropicDirectBrainAttachmentTest {

    private val http = mockk<AnthropicHttpTransport>()
    private val reqSlot = slot<AnthropicRequest>()

    private val knownSha = "0f".repeat(32) // 64-hex sha256 shape
    private val knownBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4, 5)

    /** Resolves only [knownSha] → (knownBytes, "png"); every other sha is a miss (null/null). */
    private val fakeReader = object : AttachmentReader {
        override fun readBytes(sha256: String): ByteArray? = knownBytes.takeIf { sha256 == knownSha }
        override fun findExtension(sha256: String): String? = "png".takeIf { sha256 == knownSha }
    }

    private fun brain() = AnthropicDirectBrain(
        modelId = "claude-opus-4-8",
        http = http,
        attachmentReader = fakeReader,
        thinkingEnabled = { false },
        effort = { "high" },
    )

    @BeforeEach
    fun stub() {
        coEvery { http.postStream(capture(reqSlot), any()) } returns ApiResult.Success(Unit)
    }

    @Test
    fun `image part hydrates to a base64 block with the extension-derived media type`() = runBlocking {
        val msg = ChatMessage(
            role = "user",
            parts = listOf(ContentPart.Image(sha256 = knownSha, mime = "image/png")),
        )
        brain().chatStream(listOf(msg), tools = null, maxTokens = 1024) { /* drain */ }

        val imageBlock = reqSlot.captured.messages
            .flatMap { it.content }
            .single { it.type == "image" }
        // Byte-identical: the block data is exactly the standard Base64 of the reader's bytes,
        // proving the same hydration path the old SessionAttachmentAccess.store.readBlocking used.
        assertEquals(Base64.getEncoder().encodeToString(knownBytes), imageBlock.source!!.data)
        assertEquals("image/png", imageBlock.source!!.mediaType)
    }

    @Test
    fun `unresolved sha256 is skipped rather than emitting a partial image block`() = runBlocking {
        val msg = ChatMessage(
            role = "user",
            parts = listOf(ContentPart.Image(sha256 = "ab".repeat(32), mime = "image/png")),
        )
        brain().chatStream(listOf(msg), tools = null, maxTokens = 1024) { /* drain */ }

        val imageBlock = reqSlot.captured.messages
            .flatMap { it.content }
            .firstOrNull { it.type == "image" }
        assertNull(imageBlock, "a reader miss must drop the image block, not hydrate a partial one")
    }
}
