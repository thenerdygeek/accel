package com.workflow.orchestrator.agent.loop.queue

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UnifiedMessageQueueTest {
    private fun q() = UnifiedMessageQueue("s1", persistence = null)
    private fun m(id: String, kind: QueueSourceKind, ts: Long, prio: Int, body: String = id, key: String? = null, meta: Map<String, String> = emptyMap()) =
        QueuedMessage(id, kind, body, ts, prio, key, meta)

    @Test
    fun `empty queue drains to nothing`() {
        assertTrue(q().isEmpty())
        assertEquals(emptyList<DrainGroup>(), q().drainGrouped())
    }

    @Test
    fun `drain groups by source in earliest-timestamp order`() {
        val q = q()
        q.enqueue(m("b1", QueueSourceKind.BACKGROUND, ts = 10, prio = 50))   // earliest
        q.enqueue(m("u1", QueueSourceKind.USER, ts = 20, prio = 100))         // later, higher prio
        val groups = q.drainGrouped()
        // earliest-first: BACKGROUND group precedes USER group despite USER's higher priority
        assertEquals(listOf(QueueSourceKind.BACKGROUND, QueueSourceKind.USER), groups.map { it.kind })
        assertTrue(q.isEmpty())
    }

    @Test
    fun `priority breaks ties at equal timestamp`() {
        val q = q()
        q.enqueue(m("mon", QueueSourceKind.MONITOR, ts = 5, prio = 30))
        q.enqueue(m("usr", QueueSourceKind.USER, ts = 5, prio = 100))
        // same ts → higher priority first → USER group before MONITOR group
        assertEquals(listOf(QueueSourceKind.USER, QueueSourceKind.MONITOR), q.drainGrouped().map { it.kind })
    }

    @Test
    fun `coalesce replaces an earlier same-key item latest-wins`() {
        val q = q()
        q.enqueue(m("b1", QueueSourceKind.BACKGROUND, ts = 1, prio = 50, body = "old", key = "bg7"))
        q.enqueue(m("b2", QueueSourceKind.BACKGROUND, ts = 2, prio = 50, body = "new", key = "bg7"))
        val groups = q.drainGrouped()
        assertEquals(1, groups.size)
        assertTrue(groups[0].framedText.contains("new"))
        assertFalse(groups[0].framedText.contains("old"))
    }

    @Test
    fun `drain group carries the policy reset and defer flags`() {
        val q = q()
        q.enqueue(m("u", QueueSourceKind.USER, ts = 1, prio = 100))
        q.enqueue(m("mo", QueueSourceKind.MONITOR, ts = 2, prio = 30))
        val byKind = q.drainGrouped().associateBy { it.kind }
        assertTrue(byKind[QueueSourceKind.USER]!!.resetsUserSilenceCounter)
        assertTrue(byKind[QueueSourceKind.USER]!!.defersCompletion)
        assertFalse(byKind[QueueSourceKind.MONITOR]!!.resetsUserSilenceCounter)
        assertFalse(byKind[QueueSourceKind.MONITOR]!!.defersCompletion)
    }

    @Test
    fun `remove deletes a single pending item`() {
        val q = q()
        q.enqueue(m("u1", QueueSourceKind.USER, ts = 1, prio = 100))
        q.enqueue(m("u2", QueueSourceKind.USER, ts = 2, prio = 100))
        assertTrue(q.remove("u1"))
        assertFalse(q.remove("nope"))
        assertEquals(listOf("u2"), q.pendingIds())
    }

    @org.junit.jupiter.api.Test
    fun `durable items reload into a fresh queue and user items do not persist`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
        val p = QueuePersistence(dir)
        val q1 = UnifiedMessageQueue("s1", p)
        q1.enqueue(m("bg", QueueSourceKind.BACKGROUND, ts = 1, prio = 50, key = "k"))
        q1.enqueue(m("usr", QueueSourceKind.USER, ts = 2, prio = 100))  // durable=false
        val q2 = UnifiedMessageQueue("s1", p)                            // reconstruct from disk
        assertEquals(listOf("bg"), q2.pendingIds())                     // only the durable item survives
    }

    // ── Bug 4 Leg 2: close-on-exit → fresh turn ─────────────────────────────────────────────────
    // The loop closes the queue at its final exit so a USER message typed a beat too late is
    // rejected (and the controller redirects it to a fresh turn) instead of rotting in a doomed
    // queue. Durable async sources (delegation/background/monitor) still persist+replay, so they
    // are ACCEPTED even when closed.

    @Test
    fun `enqueue after close rejects a USER (non-durable) item`() {
        val q = q()
        q.close()
        assertFalse(q.enqueue(m("u1", QueueSourceKind.USER, ts = 1, prio = 100)))
        assertTrue(q.isEmpty()) { "A rejected USER item must not land in the queue" }
    }

    @Test
    fun `enqueue after close still accepts a durable item`() {
        val q = q()
        q.close()
        assertTrue(q.enqueue(m("bg", QueueSourceKind.BACKGROUND, ts = 1, prio = 50))) {
            "Durable sources persist+replay, so they must be accepted even when closed"
        }
        assertEquals(listOf("bg"), q.pendingIds())
    }

    @Test
    fun `drainGroupedOrClose on an empty queue closes it so a later USER enqueue is rejected`() {
        val q = q()
        // Atomic: the exit-time empty-check and the close happen under the same lock, so there is
        // no window for a racing USER enqueue to land between "found empty" and "closed".
        assertEquals(emptyList<DrainGroup>(), q.drainGroupedOrClose())
        assertTrue(q.isClosed())
        assertFalse(q.enqueue(m("late", QueueSourceKind.USER, ts = 9, prio = 100)))
    }

    @Test
    fun `drainGroupedOrClose with a pending deferring USER item drains and stays open`() {
        val q = q()
        q.enqueue(m("u1", QueueSourceKind.USER, ts = 1, prio = 100))
        val groups = q.drainGroupedOrClose()
        assertEquals(listOf(QueueSourceKind.USER), groups.map { it.kind })
        assertFalse(q.isClosed()) { "A deferring drain means the loop continues — queue stays open" }
        assertTrue(q.enqueue(m("u2", QueueSourceKind.USER, ts = 2, prio = 100))) {
            "The loop is still live after a deferring drain, so steering must still be accepted"
        }
    }

    @Test
    fun `drainGroupedOrClose with only a non-deferring MONITOR group closes the queue`() {
        val q = q()
        // MONITOR defersCompletion=false — the loop will exit after injecting it, so the queue
        // must close (a USER racing in right after the drain is redirected, not silently kept).
        q.enqueue(m("mon", QueueSourceKind.MONITOR, ts = 1, prio = 30))
        val groups = q.drainGroupedOrClose()
        assertEquals(listOf(QueueSourceKind.MONITOR), groups.map { it.kind })
        assertTrue(q.isClosed())
        assertFalse(q.enqueue(m("late", QueueSourceKind.USER, ts = 2, prio = 100)))
        assertTrue(q.enqueue(m("bg", QueueSourceKind.BACKGROUND, ts = 3, prio = 50))) {
            "Durable sources are still accepted after close"
        }
    }

    @Test
    fun `reopen re-enables USER enqueue after close`() {
        val q = q()
        q.close()
        assertFalse(q.enqueue(m("u1", QueueSourceKind.USER, ts = 1, prio = 100)))
        q.reopen()
        assertFalse(q.isClosed())
        assertTrue(q.enqueue(m("u2", QueueSourceKind.USER, ts = 2, prio = 100)))
        assertEquals(listOf("u2"), q.pendingIds())
    }

    // ── Bug 4 Leg 3: promote USER, preserve durable ─────────────────────────────────────────────

    @Test
    fun `clearNonDurable removes USER items and returns their ids but preserves durable items`() {
        val q = q()
        q.enqueue(m("u1", QueueSourceKind.USER, ts = 1, prio = 100))
        q.enqueue(m("bg", QueueSourceKind.BACKGROUND, ts = 2, prio = 50))
        q.enqueue(m("mon", QueueSourceKind.MONITOR, ts = 3, prio = 30))
        val promoted = q.clearNonDurable()
        assertEquals(listOf("u1"), promoted) { "Only the non-durable USER id is returned for promotion" }
        assertEquals(listOf("bg", "mon"), q.pendingIds()) {
            "Durable delegation/background/monitor items must survive for replay on resume"
        }
    }

    @Test
    fun `clearNonDurable on a queue with no USER items returns empty and keeps durable items`() {
        val q = q()
        q.enqueue(m("bg", QueueSourceKind.BACKGROUND, ts = 1, prio = 50))
        assertEquals(emptyList<String>(), q.clearNonDurable())
        assertEquals(listOf("bg"), q.pendingIds())
    }

    // ── L4: non-consuming durable-count peek for the completed-session resume guard ──────────────

    @Test
    fun `pendingDurableCount counts durable items without consuming them`() {
        val q = q()
        q.enqueue(m("bg", QueueSourceKind.BACKGROUND, ts = 1, prio = 50))
        q.enqueue(m("mon", QueueSourceKind.MONITOR, ts = 2, prio = 30))
        q.enqueue(m("usr", QueueSourceKind.USER, ts = 3, prio = 100))  // non-durable → excluded
        assertEquals(2, q.pendingDurableCount())
        // Non-consuming: a second call sees the same items and the queue can still drain them.
        assertEquals(2, q.pendingDurableCount())
        assertEquals(listOf("bg", "mon", "usr"), q.pendingIds())
    }

    @Test
    fun `pendingDurableCount is zero for an empty queue and for a USER-only queue`() {
        val q = q()
        assertEquals(0, q.pendingDurableCount())
        q.enqueue(m("usr", QueueSourceKind.USER, ts = 1, prio = 100))
        assertEquals(0, q.pendingDurableCount())
    }

    @Test
    fun `pendingDurableCount sees persisted durable items reloaded into a fresh idle-session queue`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
        // The completed-session resume guard probes an IDLE session whose in-memory queue instance
        // may never have been created — queueForSession reconstructs it from disk. Pin that a fresh
        // instance reloads the persisted durable item so the peek is not blind to it.
        val p = QueuePersistence(dir)
        val q1 = UnifiedMessageQueue("s1", p)
        q1.enqueue(m("mon", QueueSourceKind.MONITOR, ts = 1, prio = 30))
        val q2 = UnifiedMessageQueue("s1", p)  // reconstruct from disk (idle session)
        assertEquals(1, q2.pendingDurableCount())
    }

    // ── L7: non-consuming durable-item peek for the wake-card synthesis into the hydration push ────

    @Test
    fun `peekDurable returns durable items without consuming them`() {
        val q = q()
        q.enqueue(m("bg", QueueSourceKind.BACKGROUND, ts = 1, prio = 50))
        q.enqueue(m("mon", QueueSourceKind.MONITOR, ts = 2, prio = 30))
        q.enqueue(m("usr", QueueSourceKind.USER, ts = 3, prio = 100))  // non-durable → excluded
        assertEquals(listOf("bg", "mon"), q.peekDurable().map { it.id })
        // Non-consuming: a second peek sees the same items AND the later drain still delivers all three.
        assertEquals(listOf("bg", "mon"), q.peekDurable().map { it.id })
        assertEquals(3, q.drainGrouped().sumOf { it.ids.size })
    }

    @Test
    fun `peekDurable carries the meta card so cards can be synthesized before the drain`() {
        val q = q()
        q.enqueue(m("mon", QueueSourceKind.MONITOR, ts = 1, prio = 30, meta = mapOf("card" to "{}")))
        assertEquals(mapOf("card" to "{}"), q.peekDurable().single().meta)
    }

    @Test
    fun `peekDurable is empty for an empty queue and for a USER-only queue`() {
        assertTrue(q().peekDurable().isEmpty())
        val q = q()
        q.enqueue(m("usr", QueueSourceKind.USER, ts = 1, prio = 100))
        assertTrue(q.peekDurable().isEmpty())
    }
}
