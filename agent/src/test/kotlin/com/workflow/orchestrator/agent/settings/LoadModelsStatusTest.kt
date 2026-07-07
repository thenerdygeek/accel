package com.workflow.orchestrator.agent.settings

import com.workflow.orchestrator.core.ai.dto.ListModelsResponse
import com.workflow.orchestrator.core.ai.dto.ModelInfo
import com.workflow.orchestrator.core.model.ApiResult
import com.workflow.orchestrator.core.model.ErrorType
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Lenient decoder — the mock body carries an `object` key absent from [ModelInfo]. */
private val lenientJson = Json { ignoreUnknownKeys = true }

class LoadModelsStatusTest {
    @Test fun `timeout yields a red timeout status`() {
        val s = loadModelsStatus(ApiResult.Error(ErrorType.TIMEOUT, "timed out"))
        assertTrue(s.text.contains("timed out", ignoreCase = true))
        assertTrue(s.isError)
    }

    @Test fun `empty success yields an explicit no-models status`() {
        val s = loadModelsStatus(ApiResult.Success(ListModelsResponse(data = emptyList())))
        assertTrue(s.text.contains("No models", ignoreCase = true))
        assertTrue(s.isError)
    }

    @Test fun `non-empty success yields a loaded status`() {
        val s = loadModelsStatus(ApiResult.Success(ListModelsResponse(data = listOf(ModelInfo(id = "m1")))))
        assertTrue(s.text.contains("1 models", ignoreCase = true))
        assertTrue(!s.isError)
    }

    @Test fun `mock body decodes into ListModelsResponse, shape parity closes ISSUE-7`() {
        // The literal body the mock returns (SourcegraphMockRoutes.kt:31-45) — asserted WITHOUT
        // touching the mock. If this decodes cleanly, the spinner is NOT a shape/parse mismatch
        // (explore-issues flag 2) — the fix is the bounded timeout, not aligning the mock.
        val mockBody = "{\"data\":[{\"id\":\"anthropic::2024-10-22::claude-sonnet-mock\"," +
            "\"object\":\"model\",\"owned_by\":\"anthropic\",\"created\":1730000000}]}"
        val parsed = lenientJson.decodeFromString(ListModelsResponse.serializer(), mockBody)
        assertEquals(1, parsed.data.size)
        assertEquals("anthropic::2024-10-22::claude-sonnet-mock", parsed.data.first().id)
    }
}
