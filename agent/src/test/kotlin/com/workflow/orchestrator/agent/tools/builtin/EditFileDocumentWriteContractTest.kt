package com.workflow.orchestrator.agent.tools.builtin

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Source-text structural contract for [EditFileTool.writeViaDocument] — the editor/Document
 * write path that runs whenever the edited file is backed by a live IntelliJ `Document`
 * (i.e. essentially every text file in an open project).
 *
 * This path CANNOT be exercised by the MockK + `@TempDir` unit harness: with no live
 * `Application`, `findVirtualFile` returns null and `execute` falls through to the
 * `writeViaFileIo` java.io path (which writes to disk and is therefore correct). So the
 * Document path's two latent bugs are invisible to behavioural unit tests and are pinned
 * here as source-text assertions instead — the same approach used by [RefactorRenameToolTest]
 * ("Source-text structural tests pin the F4 fixes in the tool source") and SpillingWiringTest.
 *
 * The two bugs this guards against:
 *
 *  1. **No disk flush.** `Document.replaceString` mutates only IntelliJ's in-memory document.
 *     An external `git diff` (run via run_command) reads the DISK, so it sees nothing until
 *     a save trigger (Ctrl+S, frame deactivation, build-through-IDE) happens to fire. The
 *     write path must call `FileDocumentManager.saveDocument(...)` so the agent's own
 *     follow-up `git diff` is trustworthy.
 *
 *  2. **No undo registration.** The bare coroutine `writeAction { }` builder acquires only
 *     the write LOCK; it does NOT open a `CommandProcessor` command, so the IDE `UndoManager`
 *     never records the change and Ctrl+Z in the editor does nothing. The mutation must run
 *     inside `WriteCommandAction.runWriteCommandAction(...)` (a write action wrapped in a
 *     command) — the same undo-aware path every other write tool in the module uses
 *     (FormatCodeTool, OptimizeImportsTool, RefactorRenameTool, and the project Action files).
 *
 *  3. **Swallowed cancellation.** Both suspend write tiers wrap a coroutine SUSPENSION POINT in a
 *     generic `catch (_: Exception) { false }` — `writeViaDocument` at `withContext(Dispatchers.EDT)`,
 *     `writeViaVfs` at the suspend `writeAction { }`. A cooperative coroutine cancel throws
 *     `CancellationException` at that suspension point; without a PRECEDING
 *     `catch (e: CancellationException) { throw e }` guard (the canonical `RunCommandTool` pattern)
 *     the CE is caught and mis-reported as a false "tier failed" — cascading the write chain to the
 *     next tier and breaking structured-concurrency teardown, contra `agent/CLAUDE.md`
 *     ("CancellationException: Always re-thrown (never swallowed)"). Kotlin matches catch clauses
 *     top-to-bottom, so the typed clause MUST sit before the generic one or it is shadowed. Pinned
 *     by the two re-throw-ordering tests below. (Tier 3 `writeViaFileIo` is a non-suspend `private
 *     fun` with no suspension point, so its `catch (_: Exception)` cannot receive a coroutine CE —
 *     it is deliberately left unguarded and has no corresponding test.)
 */
class EditFileDocumentWriteContractTest {

    @Test
    fun `writeViaDocument flushes the document to disk`() {
        val body = writeViaDocumentBody()
        assertTrue(
            body.contains("saveDocument("),
            "writeViaDocument must call FileDocumentManager.saveDocument(...) so the in-memory " +
                "edit is flushed to disk — otherwise an external `git diff` sees no change until " +
                "the user presses Ctrl+S. Body was:\n$body"
        )
    }

    @Test
    fun `writeViaDocument registers the edit for undo via a command`() {
        val body = writeViaDocumentBody()
        assertTrue(
            body.contains("runWriteCommandAction"),
            "writeViaDocument must perform the document mutation inside " +
                "WriteCommandAction.runWriteCommandAction(...) so the IDE UndoManager records it " +
                "and Ctrl+Z works. A bare writeAction { } only takes the write lock and is NOT " +
                "undoable. Body was:\n$body"
        )
    }

    @Test
    fun `writeViaDocument re-throws CancellationException before the generic catch`() {
        assertCancellationReThrowPrecedesGenericCatch(writeViaDocumentBody(), "writeViaDocument")
    }

    @Test
    fun `writeViaVfs re-throws CancellationException before the generic catch`() {
        assertCancellationReThrowPrecedesGenericCatch(writeViaVfsBody(), "writeViaVfs")
    }

    /**
     * Asserts a suspend write tier re-throws coroutine cancellation instead of swallowing it: a
     * `catch (e: CancellationException) { throw e }` must appear, must re-throw, and must be ORDERED
     * before the tier's generic `catch (_: Exception)` no-op (Kotlin evaluates catch clauses in
     * source order, so a generic-first arrangement would shadow the typed clause and swallow the CE).
     * The generic guard is located via `lastIndexOf` because `writeViaVfs` also has an inner empty
     * `catch (_: Exception) { }` around `vFile.refresh(...)`; the outer no-op that returns `false`
     * (the one the CE guard must precede) is the LAST such clause in the tier.
     */
    private fun assertCancellationReThrowPrecedesGenericCatch(body: String, methodName: String) {
        val ceIndex = body.indexOf("catch (e: CancellationException)")
        assertTrue(
            ceIndex >= 0,
            "$methodName must re-throw coroutine cancellation via a " +
                "`catch (e: CancellationException) { throw e }` guard so a cooperative cancel at its " +
                "suspension point is not swallowed by the generic `catch (_: Exception) { false }` and " +
                "mis-reported as a tier failure. Body was:\n$body"
        )
        val genericIndex = body.lastIndexOf("catch (_: Exception)")
        assertTrue(
            genericIndex > ceIndex,
            "$methodName's CancellationException re-throw must appear BEFORE the generic " +
                "`catch (_: Exception)` — Kotlin matches catch clauses top-to-bottom, so a generic " +
                "clause placed first intercepts CancellationException and swallows it. Body was:\n$body"
        )
        val throwIndex = body.indexOf("throw e", ceIndex)
        assertTrue(
            throwIndex in (ceIndex + 1) until genericIndex,
            "$methodName's CancellationException catch must RE-THROW (`throw e`) between the typed " +
                "clause and the generic catch, not merely declare the clause. Body was:\n$body"
        )
    }

    /**
     * Extracts just the `writeViaDocument` method body from the production source, so the
     * KDoc/documentation strings elsewhere in EditFileTool.kt that mention "WriteCommandAction"
     * cannot produce a false green.
     */
    private fun writeViaDocumentBody(): String {
        val source = locateEditFileToolSource().readText()
        // `internal` (not `private`) so EditFilePersistenceFixtureTest can drive it against a real
        // Document to pin the silent-no-op data-loss guard (bug #3).
        val start = source.indexOf("internal suspend fun writeViaDocument")
        assertTrue(start >= 0, "Could not find writeViaDocument in EditFileTool.kt")
        val end = source.indexOf("private suspend fun writeViaVfs", start)
        assertTrue(end > start, "Could not find writeViaVfs boundary after writeViaDocument")
        return source.substring(start, end)
    }

    /**
     * Extracts just the `writeViaVfs` method body (the VFS `setBinaryContent` write tier used when
     * the file is not backed by a live Document). Sliced from its signature to the next method
     * (`writeViaFileIo`) so KDoc/documentation strings elsewhere in EditFileTool.kt can't false-green.
     */
    private fun writeViaVfsBody(): String {
        val source = locateEditFileToolSource().readText()
        val start = source.indexOf("private suspend fun writeViaVfs")
        assertTrue(start >= 0, "Could not find writeViaVfs in EditFileTool.kt")
        val end = source.indexOf("private fun writeViaFileIo", start)
        assertTrue(end > start, "Could not find writeViaFileIo boundary after writeViaVfs")
        return source.substring(start, end)
    }

    /**
     * Resolves EditFileTool.kt across Gradle (cwd = worktree root), IntelliJ runner
     * (cwd = module dir), and worktree-parent execution contexts. Mirrors
     * SpillingWiringTest.locateSourceRoot().
     */
    private fun locateEditFileToolSource(): File {
        val rel = "com/workflow/orchestrator/agent/tools/builtin/EditFileTool.kt"
        val cwd = File(System.getProperty("user.dir"))
        listOf(
            File(cwd, "agent/src/main/kotlin/$rel"),
            File(cwd, "src/main/kotlin/$rel"),
            File(cwd.parentFile ?: cwd, "agent/src/main/kotlin/$rel"),
        ).forEach { if (it.isFile) return it }
        throw IllegalStateException("Cannot locate EditFileTool.kt from cwd=${cwd.absolutePath}")
    }
}
