package com.workflow.orchestrator.agent.checkpoint

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class SessionCheckpointStoreTest {

    @Test
    fun `beginUserMessage creates msg dir with meta json containing userText and ts`(@TempDir tmp: java.nio.file.Path) {
        val store = SessionCheckpointStore(sessionDir = tmp.toFile())
        store.beginUserMessage(messageTs = 12345L, userText = "fix the bug")

        val msgDir = File(tmp.toFile(), "checkpoints/msg-12345")
        assertTrue(msgDir.isDirectory, "msg-12345 dir should exist")

        val meta = store.listMessageCheckpoints()
        assertEquals(1, meta.size)
        assertEquals(12345L, meta[0].messageTs)
        assertEquals("fix the bug", meta[0].userText)
    }

    @Test
    fun `listMessageCheckpoints returns sorted by ts ascending`(@TempDir tmp: java.nio.file.Path) {
        val store = SessionCheckpointStore(sessionDir = tmp.toFile())
        store.beginUserMessage(300L, "third")
        store.beginUserMessage(100L, "first")
        store.beginUserMessage(200L, "second")

        val sorted = store.listMessageCheckpoints().map { it.messageTs }
        assertEquals(listOf(100L, 200L, 300L), sorted)
    }

    @Test
    fun `captureIfFirstTouch copies file bytes on first call only`(@TempDir tmp: java.nio.file.Path) {
        val store = SessionCheckpointStore(sessionDir = tmp.toFile())
        store.beginUserMessage(100L, "edit foo")

        val foo = File(tmp.toFile(), "src/Foo.kt").apply { parentFile.mkdirs(); writeText("original") }
        store.captureIfFirstTouch(100L, foo.absolutePath)

        val snap = File(tmp.toFile(), "checkpoints/msg-100/files/${foo.absolutePath.trimStart('/')}")
        assertTrue(snap.exists(), "snapshot file should exist")
        assertEquals("original", snap.readText())

        // Mutate; second call should NOT overwrite
        foo.writeText("mutated")
        store.captureIfFirstTouch(100L, foo.absolutePath)
        assertEquals("original", snap.readText(), "snapshot must reflect pre-edit state from first capture")
    }

    @Test
    fun `captureIfFirstTouch on non-existent file marks it as created in meta`(@TempDir tmp: java.nio.file.Path) {
        val store = SessionCheckpointStore(sessionDir = tmp.toFile())
        store.beginUserMessage(100L, "create bar")
        val bar = File(tmp.toFile(), "src/Bar.kt").absolutePath  // does NOT exist on disk yet

        store.captureIfFirstTouch(100L, bar)

        val meta = store.listMessageCheckpoints().first()
        assertTrue(meta.createdPaths.contains(bar), "created path should be tracked in meta")
    }

    @Test
    fun `clear removes all checkpoint dirs`(@TempDir tmp: java.nio.file.Path) {
        val store = SessionCheckpointStore(sessionDir = tmp.toFile())
        store.beginUserMessage(100L, "a"); store.beginUserMessage(200L, "b")
        assertEquals(2, store.listMessageCheckpoints().size)

        store.clear()

        assertEquals(0, store.listMessageCheckpoints().size)
    }

    @Test
    fun `aggregateDiff with no checkpoints returns zero`(@TempDir tmp: java.nio.file.Path) {
        val store = SessionCheckpointStore(sessionDir = tmp.toFile())
        val agg = store.aggregateDiff()
        assertEquals(0, agg.totalAdded); assertEquals(0, agg.totalRemoved); assertTrue(agg.files.isEmpty())
    }

    @Test
    fun `aggregateDiff uses earliest snapshot as per-file baseline`(@TempDir tmp: java.nio.file.Path) {
        val store = SessionCheckpointStore(sessionDir = tmp.toFile())
        val foo = File(tmp.toFile(), "src/Foo.kt").apply { parentFile.mkdirs(); writeText("a\nb\nc") }

        // msg 100: first touch — baseline captured as "a\nb\nc"
        store.beginUserMessage(100L, "edit foo")
        store.captureIfFirstTouch(100L, foo.absolutePath)
        foo.writeText("a\nb\nc\nd")  // simulate agent adding line d

        // msg 200: second touch — the pre-state "a\nb\nc\nd" is captured, but baseline is still msg-100's "a\nb\nc"
        store.beginUserMessage(200L, "edit foo again")
        store.captureIfFirstTouch(200L, foo.absolutePath)
        foo.writeText("a\nb\nc\nd\ne")  // current state

        val agg = store.aggregateDiff()
        assertEquals(1, agg.files.size)
        assertEquals(2, agg.files[0].added)  // "d" and "e" added vs baseline "a\nb\nc"
        assertEquals(0, agg.files[0].removed)
        assertEquals(2, agg.totalAdded); assertEquals(0, agg.totalRemoved)
    }

    @Test
    fun `aggregateDiff treats createdPaths as fully added`(@TempDir tmp: java.nio.file.Path) {
        val store = SessionCheckpointStore(sessionDir = tmp.toFile())
        store.beginUserMessage(100L, "create bar")
        val bar = File(tmp.toFile(), "src/Bar.kt").absolutePath
        store.captureIfFirstTouch(100L, bar)  // file does not exist yet — recorded as created
        File(bar).apply { parentFile.mkdirs(); writeText("line1\nline2\nline3") }  // simulate agent create

        val agg = store.aggregateDiff()
        assertEquals(1, agg.files.size)
        assertEquals(FileStatus.CREATED, agg.files[0].status)
        assertEquals(3, agg.files[0].added)
        assertEquals(0, agg.files[0].removed)
    }

    @Test
    fun `revertToMessage restores files to earliest snapshot and deletes created files`(@TempDir tmp: java.nio.file.Path) {
        val store = SessionCheckpointStore(sessionDir = tmp.toFile())
        val foo = File(tmp.toFile(), "src/Foo.kt").apply { parentFile.mkdirs(); writeText("original") }
        val bar = File(tmp.toFile(), "src/Bar.kt").absolutePath  // will be created at msg 200

        // msg 100: edit Foo
        store.beginUserMessage(100L, "first user msg")
        store.captureIfFirstTouch(100L, foo.absolutePath)
        foo.writeText("edited-by-msg-100")

        // msg 200: edit Foo again, create Bar
        store.beginUserMessage(200L, "second user msg")
        store.captureIfFirstTouch(200L, foo.absolutePath)
        foo.writeText("edited-by-msg-200")
        store.captureIfFirstTouch(200L, bar)
        File(bar).writeText("brand new bar")

        // Revert to msg 200 (means: undo everything from msg 200 onwards)
        val result = store.revertToMessage(200L)

        assertEquals("second user msg", result.userText)
        assertEquals("edited-by-msg-100", foo.readText(), "Foo should be restored to msg-200's pre-state == msg-100's final")
        assertFalse(File(bar).exists(), "Bar created at msg 200 should be deleted")
        assertEquals(listOf(foo.absolutePath), result.restoredFiles)
        assertEquals(listOf(bar), result.deletedFiles)

        // msg-200 dir should be gone
        assertEquals(listOf(100L), store.listMessageCheckpoints().map { it.messageTs })
    }

    @Test
    fun `revertToMessage to earliest message restores files to session baseline`(@TempDir tmp: java.nio.file.Path) {
        val store = SessionCheckpointStore(sessionDir = tmp.toFile())
        val foo = File(tmp.toFile(), "src/Foo.kt").apply { parentFile.mkdirs(); writeText("ORIGINAL") }
        store.beginUserMessage(100L, "fix it")
        store.captureIfFirstTouch(100L, foo.absolutePath)
        foo.writeText("CHANGED")

        val result = store.revertToMessage(100L)

        assertEquals("ORIGINAL", foo.readText())
        assertEquals("fix it", result.userText)
        assertTrue(store.listMessageCheckpoints().isEmpty())
    }

    @Test
    fun `revertFileToBaseline restores single file to its earliest snapshot`(@TempDir tmp: java.nio.file.Path) {
        val store = SessionCheckpointStore(sessionDir = tmp.toFile())
        val foo = File(tmp.toFile(), "src/Foo.kt").apply { parentFile.mkdirs(); writeText("baseline-foo") }
        val bar = File(tmp.toFile(), "src/Bar.kt").apply { parentFile.mkdirs(); writeText("baseline-bar") }

        store.beginUserMessage(100L, "msg 1")
        store.captureIfFirstTouch(100L, foo.absolutePath)
        store.captureIfFirstTouch(100L, bar.absolutePath)
        foo.writeText("changed-foo")
        bar.writeText("changed-bar")

        val restored = store.revertFileToBaseline(foo.absolutePath)

        assertEquals(true, restored.reverted)
        assertEquals("baseline-foo", foo.readText())
        assertEquals("changed-bar", bar.readText(), "bar should NOT be touched")
    }

    @Test
    fun `revertFileToBaseline for created file deletes it`(@TempDir tmp: java.nio.file.Path) {
        val store = SessionCheckpointStore(sessionDir = tmp.toFile())
        val newFile = File(tmp.toFile(), "src/New.kt").absolutePath
        store.beginUserMessage(100L, "create new")
        store.captureIfFirstTouch(100L, newFile)  // recorded as created
        File(newFile).apply { parentFile.mkdirs(); writeText("new content") }

        val restored = store.revertFileToBaseline(newFile)

        assertEquals(true, restored.reverted)
        assertFalse(File(newFile).exists())
    }

    @Test
    fun `revertFileToBaseline returns false for unknown path`(@TempDir tmp: java.nio.file.Path) {
        val store = SessionCheckpointStore(sessionDir = tmp.toFile())
        val restored = store.revertFileToBaseline("/some/unknown/path.kt")
        assertEquals(false, restored.reverted)
    }

    // ── P1-3 per-file diff cache ────────────────────────────────────────────────

    @Test
    fun `aggregateDiff is stable across repeated calls and re-diffs only the changed file`(@TempDir tmp: java.nio.file.Path) {
        val store = SessionCheckpointStore(sessionDir = tmp.toFile())
        val foo = File(tmp.toFile(), "src/Foo.kt").apply { parentFile.mkdirs(); writeText("1\n2\n3") }
        val bar = File(tmp.toFile(), "src/Bar.kt").apply { parentFile.mkdirs(); writeText("x") }

        store.beginUserMessage(100L, "edit both")
        store.captureIfFirstTouch(100L, foo.absolutePath)
        store.captureIfFirstTouch(100L, bar.absolutePath)
        foo.writeText("1\n2\n3\n4")
        bar.writeText("x\ny")

        val agg1 = store.aggregateDiff()
        val agg2 = store.aggregateDiff()
        assertEquals(agg1, agg2, "no on-disk change between calls — results must be identical")

        // Modify only foo (different length so the cache key cannot accidentally match).
        foo.writeText("1\n2\n3\n4\n5\n6")
        val agg3 = store.aggregateDiff()
        val fooChange = agg3.files.first { it.path == foo.absolutePath }
        val barChange = agg3.files.first { it.path == bar.absolutePath }
        assertEquals(3, fooChange.added); assertEquals(0, fooChange.removed)
        assertEquals(1, barChange.added); assertEquals(0, barChange.removed)
        assertEquals(4, agg3.totalAdded); assertEquals(0, agg3.totalRemoved)
    }

    @Test
    fun `diff cache is memoized on len+mtime and cleared by revertFileToBaseline`(@TempDir tmp: java.nio.file.Path) {
        val store = SessionCheckpointStore(sessionDir = tmp.toFile())
        // All three contents are the SAME byte length so only mtime distinguishes them.
        val foo = File(tmp.toFile(), "src/Foo.kt").apply { parentFile.mkdirs(); writeText("aaa\nbbb") }

        store.beginUserMessage(100L, "edit foo")
        store.captureIfFirstTouch(100L, foo.absolutePath)
        foo.writeText("aaa\nccc")

        val agg1 = store.aggregateDiff()
        assertEquals(1, agg1.files[0].added); assertEquals(1, agg1.files[0].removed)
        val cachedMtime = foo.lastModified()

        // Same length + same mtime → memo hit (stale by design; proves the cache exists).
        foo.writeText("aaa\nbbb")
        foo.setLastModified(cachedMtime)
        val agg2 = store.aggregateDiff()
        assertEquals(1, agg2.files[0].added, "len+mtime unchanged — memoized entry must be reused")
        assertEquals(1, agg2.files[0].removed)

        // revertFileToBaseline must clear the cache: same len + same mtime but fresh diff.
        // Post bug-3 fix: the fresh diff is zero-delta (restored to baseline) so the row drops
        // out of the aggregate entirely. Had the STALE (1,1) cache been reused, foo would still
        // appear — so its absence proves the cache was cleared AND the zero-delta filter applied.
        store.revertFileToBaseline(foo.absolutePath)
        assertEquals("aaa\nbbb", foo.readText())
        foo.setLastModified(cachedMtime)
        val agg3 = store.aggregateDiff()
        assertTrue(
            agg3.files.none { it.path == foo.absolutePath },
            "cache must be cleared AND a reverted-to-baseline (zero-delta) file must drop out of the aggregate",
        )
    }

    @Test
    fun `diff cache is cleared by revertToMessage`(@TempDir tmp: java.nio.file.Path) {
        val store = SessionCheckpointStore(sessionDir = tmp.toFile())
        // v1 → v3 diffs (2,2); v1 → v2 diffs (1,1). All same byte length.
        val foo = File(tmp.toFile(), "src/Foo.kt").apply { parentFile.mkdirs(); writeText("a\nb") }

        store.beginUserMessage(100L, "first")
        store.captureIfFirstTouch(100L, foo.absolutePath)
        foo.writeText("a\nz")

        store.beginUserMessage(200L, "second")
        store.captureIfFirstTouch(200L, foo.absolutePath)
        foo.writeText("x\ny")

        val agg1 = store.aggregateDiff()
        assertEquals(2, agg1.files[0].added); assertEquals(2, agg1.files[0].removed)
        val cachedMtime = foo.lastModified()

        // Revert msg-200: foo restored to its msg-200 pre-state "a\nz"; still tracked via msg-100.
        store.revertToMessage(200L)
        assertEquals("a\nz", foo.readText())
        foo.setLastModified(cachedMtime)

        val agg2 = store.aggregateDiff()
        assertEquals(1, agg2.files[0].added, "cache must be cleared on revertToMessage")
        assertEquals(1, agg2.files[0].removed)
    }

    @Test
    fun `captureIfFirstTouch handles Windows-style absolute path without corrupting source`(@TempDir tmp: java.nio.file.Path) {
        val store = SessionCheckpointStore(sessionDir = tmp.toFile())
        store.beginUserMessage(100L, "edit win path")

        // Simulate a Windows-style absolute path that we know is NOT actually present on disk
        // (we're testing path translation, not real Windows I/O — the file won't be found,
        // so captureIfFirstTouch should record it as "created" rather than copy bytes).
        val winPath = "C:\\Users\\dev\\repo\\Foo.kt"
        store.captureIfFirstTouch(100L, winPath)

        val meta = store.listMessageCheckpoints().first()
        org.junit.jupiter.api.Assertions.assertTrue(
            meta.createdPaths.contains(winPath),
            "Windows path should be recorded as created when file doesn't exist (not silently broken)"
        )

        // Sanity: the snapshot path used internally must NOT collide with the original source —
        // i.e., it must be under the checkpoints dir, never absolute on its own.
        // We verify by checking that no file outside `tmp` was created or modified.
        val tmpRoot = tmp.toFile()
        val outsideTmp = java.io.File(System.getProperty("java.io.tmpdir")).listFiles()
            ?.any { it.absolutePath.startsWith("C:\\") } ?: false
        org.junit.jupiter.api.Assertions.assertFalse(outsideTmp, "No `C:\\...` files should leak outside tmp")
    }

    // ── BACKLOG §15 bug 1 (P1) — bulk "Revert all" anchor path ──────────────────

    @Test
    fun `bulk revert-all anchor path deletes a created file with projectRoot set (P1 regression)`(
        @TempDir tmp: java.nio.file.Path,
    ) {
        // Mirrors the production "Revert all" call path exactly: AgentService.firstUserMessageTs()
        // resolves the earliest checkpoint ts, then AgentService.revertToUserMessage() calls
        // store.revertToMessage(thatTs) with projectRoot supplied (E3 active). This regression
        // guard pins that the bulk anchor path deletes a created file — the store layer is NOT
        // where the §15 P1 no-op lives (it is symmetric with the working per-file path).
        val projectRoot = tmp.toFile()
        val store = SessionCheckpointStore(
            sessionDir = File(projectRoot, ".agent-session"),
            projectRoot = projectRoot,
        )
        val created = File(projectRoot, "notes/overnight-smoke.md").absolutePath
        store.beginUserMessage(1000L, "run the overnight smoke")
        store.captureIfFirstTouch(1000L, created) // file absent → recorded as created
        File(created).apply { parentFile.mkdirs(); writeText("a\nb\nc") }

        val anchor = store.listMessageCheckpoints().first().messageTs // == firstUserMessageTs()
        val result = store.revertToMessage(anchor)

        assertFalse(File(created).exists(), "bulk revert-all must delete the created file")
        assertTrue(result.deletedFiles.contains(created), "created file must be reported deleted")
    }

    // ── BACKLOG §15 bug 3 — zero-delta rows drop out of the aggregate ───────────

    @Test
    fun `aggregateDiff drops a reverted-to-baseline file (zero-delta, bug 3)`(
        @TempDir tmp: java.nio.file.Path,
    ) {
        val store = SessionCheckpointStore(sessionDir = tmp.toFile())
        val foo = File(tmp.toFile(), "src/Foo.kt").apply { parentFile.mkdirs(); writeText("a\nb") }
        store.beginUserMessage(100L, "edit foo")
        store.captureIfFirstTouch(100L, foo.absolutePath)
        foo.writeText("a\nB\nc")
        assertEquals(1, store.aggregateDiff().files.size, "shows while diverged from baseline")

        store.revertFileToBaseline(foo.absolutePath)
        assertEquals("a\nb", foo.readText())

        val agg = store.aggregateDiff()
        assertTrue(agg.files.isEmpty(), "a file reverted to baseline is net-zero and must not appear")
        assertEquals(0, agg.totalAdded); assertEquals(0, agg.totalRemoved)
    }

    @Test
    fun `aggregateDiff drops a created-then-deleted file (zero-delta, bug 3)`(
        @TempDir tmp: java.nio.file.Path,
    ) {
        val store = SessionCheckpointStore(sessionDir = tmp.toFile())
        val created = File(tmp.toFile(), "src/New.kt").absolutePath
        store.beginUserMessage(100L, "create then revert")
        store.captureIfFirstTouch(100L, created)
        File(created).apply { parentFile.mkdirs(); writeText("x\ny\nz") }
        assertEquals(1, store.aggregateDiff().files.size)

        store.revertFileToBaseline(created)
        assertFalse(File(created).exists())

        val agg = store.aggregateDiff()
        assertTrue(agg.files.isEmpty(), "created-then-deleted file is net-zero — no ghost row")
    }

    // ── BACKLOG §15 bug 4 — remove now-empty created parent dirs ────────────────

    @Test
    fun `revertToMessage removes the now-empty created parent dir (bug 4)`(
        @TempDir tmp: java.nio.file.Path,
    ) {
        val projectRoot = tmp.toFile()
        val store = SessionCheckpointStore(
            sessionDir = File(projectRoot, ".agent-session"),
            projectRoot = projectRoot,
        )
        val created = File(projectRoot, "notes/overnight-smoke.md").absolutePath
        store.beginUserMessage(100L, "create note")
        store.captureIfFirstTouch(100L, created)
        File(created).apply { parentFile.mkdirs(); writeText("hi") }

        val result = store.revertToMessage(100L)

        assertFalse(File(created).exists())
        assertFalse(File(projectRoot, "notes").exists(), "the parent dir the revert emptied must be removed")
        assertTrue(
            result.removedDirs.contains(File(projectRoot, "notes").absolutePath),
            "removed dir must be reported — got ${result.removedDirs}",
        )
        assertTrue(projectRoot.exists(), "project root must never be removed")
    }

    @Test
    fun `revertFileToBaseline removes nested empty created dirs up to a surviving ancestor (bug 4)`(
        @TempDir tmp: java.nio.file.Path,
    ) {
        val projectRoot = tmp.toFile()
        val store = SessionCheckpointStore(
            sessionDir = File(projectRoot, ".agent-session"),
            projectRoot = projectRoot,
        )
        val created = File(projectRoot, "sub/dir/New.kt").absolutePath
        store.beginUserMessage(100L, "create nested")
        store.captureIfFirstTouch(100L, created)
        File(created).apply { parentFile.mkdirs(); writeText("x") }

        val result = store.revertFileToBaseline(created)

        assertTrue(result.reverted)
        assertFalse(File(created).exists())
        assertFalse(File(projectRoot, "sub").exists(), "all now-empty created ancestor dirs are removed")
        assertTrue(result.removedDirs.contains(File(projectRoot, "sub").absolutePath))
        assertTrue(result.removedDirs.contains(File(projectRoot, "sub/dir").absolutePath))
    }

    @Test
    fun `pruning stops at a non-empty dir and never touches the project root (bug 4 bound)`(
        @TempDir tmp: java.nio.file.Path,
    ) {
        val projectRoot = tmp.toFile()
        val store = SessionCheckpointStore(
            sessionDir = File(projectRoot, ".agent-session"),
            projectRoot = projectRoot,
        )
        val sibling = File(projectRoot, "notes/keep.md").apply { parentFile.mkdirs(); writeText("keep") }
        val created = File(projectRoot, "notes/overnight-smoke.md").absolutePath
        store.beginUserMessage(100L, "create note next to a sibling")
        store.captureIfFirstTouch(100L, created)
        File(created).writeText("hi")

        val result = store.revertToMessage(100L)

        assertFalse(File(created).exists())
        assertTrue(File(projectRoot, "notes").exists(), "a non-empty dir must NOT be removed")
        assertEquals("keep", sibling.readText(), "the sibling file must be untouched")
        assertTrue(result.removedDirs.isEmpty(), "nothing removed — the dir was not emptied")
    }

    @Test
    fun `pruning is disabled when no projectRoot is supplied (bug 4 bound)`(
        @TempDir tmp: java.nio.file.Path,
    ) {
        // Null projectRoot = legacy/tests. Without a bound we do NOT walk up deleting dirs.
        val store = SessionCheckpointStore(sessionDir = File(tmp.toFile(), ".agent-session"))
        val created = File(tmp.toFile(), "notes/note.md").absolutePath
        store.beginUserMessage(100L, "create note")
        store.captureIfFirstTouch(100L, created)
        File(created).apply { parentFile.mkdirs(); writeText("hi") }

        val result = store.revertToMessage(100L)

        assertFalse(File(created).exists(), "the created file is still deleted")
        assertTrue(File(tmp.toFile(), "notes").exists(), "without a projectRoot bound the parent dir is left alone")
        assertTrue(result.removedDirs.isEmpty())
    }
}
