package com.workflow.orchestrator.agent.tools.framework.maven

import com.intellij.openapi.project.Project
import io.mockk.mockk
import io.mockk.unmockkAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Regression pin for the Maven generate_sources silent no-op (BACKLOG §8).
 *
 * The bug: `RefreshExternalProjectAction.invokeFolderResolver` looked up
 * `MavenFolderResolver.resolveFoldersAndImport(List)` via a plain single-arg
 * `getMethod` — but that method is a Kotlin `suspend fun`, so the JVM signature
 * carries a trailing `Continuation`. The single-arg lookup threw
 * `NoSuchMethodException`, was swallowed, and `generate_sources` returned false.
 *
 * The fix routes the call through [invokeSuspendObj], which appends the current
 * coroutine's continuation. These tests use a local Kotlin `suspend fun` (compiled
 * to the same `(args..., Continuation)` JVM shape as the platform method) to prove
 * the seam without needing the bundled Maven plugin's live services.
 */
class InvokeSuspendObjTest {

    /** Stand-in for MavenFolderResolver: suspend methods taking a List. */
    class FakeResolver {
        suspend fun resolveFoldersAndImport(projects: List<Any>): String {
            yield() // real suspension point — exercises the COROUTINE_SUSPENDED path
            return "resolved:${projects.size}"
        }

        @Suppress("RedundantSuspendModifier")
        suspend fun echo(items: List<Any>): Int = items.size // no suspension → direct return
    }

    @AfterEach
    fun tearDown() = unmockkAll()

    @Test
    fun `plain single-arg reflection cannot find a suspend method (reproduces the bug)`() {
        // The Kotlin compiler emits resolveFoldersAndImport(List, Continuation).
        // The OLD code looked up (List) only → NoSuchMethodException → swallowed → false.
        assertThrows(NoSuchMethodException::class.java) {
            FakeResolver::class.java.getMethod("resolveFoldersAndImport", List::class.java)
        }
    }

    @Test
    fun `invokeSuspendObj appends the Continuation and returns the suspended result`() = runTest {
        val result = invokeSuspendObj(
            FakeResolver::class.java,
            "resolveFoldersAndImport",
            arrayOf<Class<*>>(List::class.java),
            arrayOf<Any?>(listOf("a", "b")),
            FakeResolver()
        )
        assertEquals("resolved:2", result)
    }

    @Test
    fun `invokeSuspendObj returns the value directly for a synchronously-completing suspend fun`() = runTest {
        val result = invokeSuspendObj(
            FakeResolver::class.java,
            "echo",
            arrayOf<Class<*>>(List::class.java),
            arrayOf<Any?>(listOf(1, 2, 3)),
            FakeResolver()
        )
        assertEquals(3, result)
    }

    @Test
    fun `resolveFoldersAndImport degrades to a structured AwaitResult on a mock project (never throws)`() = runTest {
        val project = mockk<Project>(relaxed = true)
        val result = MavenAsyncFacade.resolveFoldersAndImport(project, emptyList())
        assertTrue(
            result is MavenAsyncFacade.AwaitResult.Completed ||
                result is MavenAsyncFacade.AwaitResult.Unavailable ||
                result is MavenAsyncFacade.AwaitResult.Failed,
            "Must be a structured AwaitResult, got: $result"
        )
    }
}
