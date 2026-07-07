package com.workflow.orchestrator.agent.loop.queue

/**
 * One per-session queue carrying all four async sources. Drains at loop boundaries, ordered by
 * (timestamp asc, priority desc) and grouped by source (groups in earliest-item order). Guarded by
 * a plain JVM monitor — enqueue/remove/clear are called synchronously from EDT and IO threads, so
 * the guard must NOT be a coroutine Mutex. Durable items are persisted on every mutation.
 */
class UnifiedMessageQueue(
    private val sessionId: String,
    private val persistence: QueuePersistence?,
) {
    private val lock = Any()
    private val items = ArrayList<QueuedMessage>()

    /**
     * Bug 4 Leg 2 — set at a loop-exit boundary (atomically with the final empty-check, see
     * [drainGroupedOrClose]). While closed, [enqueue] REJECTS non-durable sources (USER) so a
     * message typed a beat too late is redirected to a fresh turn by the controller instead of
     * rotting in a queue no live loop will ever drain. Durable sources (delegation/background/
     * monitor) are still accepted — they persist to disk and replay on the next resume/wake.
     * [reopen] clears the flag when a loop (re)starts. Guarded by [lock].
     */
    private var closed = false

    init {
        persistence?.load(sessionId)?.let { synchronized(lock) { items.addAll(it) } }
    }

    /** True if the queue has been closed at a loop-exit boundary (rejects further non-durable enqueues). */
    fun isClosed(): Boolean = synchronized(lock) { closed }

    /** Close the queue (idempotent). Used by the loop's failure/cancel exits after promoting leftovers. */
    fun close() = synchronized(lock) { closed = true }

    /** Reopen the queue so a (re)starting loop accepts steering again. Called at [AgentLoop.run] entry. */
    fun reopen() = synchronized(lock) { closed = false }

    /**
     * Enqueue [msg], coalescing latest-wins by (kind, coalesceKey). Returns **false** and drops the
     * message when the queue is [closed] AND the source is non-durable (USER) — the caller must then
     * redirect it to a fresh turn. Durable sources are always accepted (they replay via persistence).
     */
    fun enqueue(msg: QueuedMessage): Boolean = synchronized(lock) {
        if (closed && !QueueSourceRegistry.policyFor(msg.kind).durable) return@synchronized false
        val key = msg.coalesceKey
        val idx = if (key == null) -1 else items.indexOfFirst { it.kind == msg.kind && it.coalesceKey == key }
        if (idx >= 0) items[idx] = msg else items.add(msg)
        persist()
        true
    }

    /**
     * Bug 4 Leg 2 — the atomic exit-time drain. Under one lock: drain every pending item (empty →
     * `emptyList`), then [close] the queue UNLESS a drained group defers completion (in which case
     * the loop continues and steering must still be accepted). So:
     *  - empty → close (the loop is exiting; a racing USER enqueue is rejected → fresh turn),
     *  - a deferring group present (USER/DELEGATION/BACKGROUND) → drain, stay OPEN (loop continues),
     *  - only non-deferring groups (MONITOR) → drain, close (the loop exits after injecting them).
     * This mirrors the caller's own exit decision (`drainSteeringIntoContextOnExit` returns
     * `groups.any { defersCompletion }` and exits iff false), collapsing the drain and the close
     * into a single linearization point so no enqueue can slip into the gap.
     */
    fun drainGroupedOrClose(): List<DrainGroup> = synchronized(lock) {
        val groups = drainGroupedLocked()
        if (groups.none { it.defersCompletion }) closed = true
        groups
    }

    /**
     * Bug 4 Leg 3 — remove and return the ids of all NON-durable (USER) pending items, leaving
     * durable delegation/background/monitor items intact so they still replay on resume. Used by
     * the controller to promote a typed follow-up to a visible bubble on completion/cancel instead
     * of silently clearing the whole queue.
     */
    fun clearNonDurable(): List<String> = synchronized(lock) {
        val ids = items.filter { !QueueSourceRegistry.policyFor(it.kind).durable }.map { it.id }
        if (ids.isNotEmpty()) {
            val idSet = ids.toHashSet()
            items.removeIf { it.id in idSet }
            // M4 (W5 leanness): no persist() — [persist] only writes the DURABLE subset, which this
            // method never touches. Removing non-durable USER items leaves the persisted set
            // byte-identical, so a persist() here is always a redundant disk write.
        }
        ids
    }

    fun isEmpty(): Boolean = synchronized(lock) { items.isEmpty() }

    /**
     * L4 — count pending DURABLE items (delegation/background/monitor) WITHOUT consuming them. The
     * completed-session resume guard probes this to decide whether an auto-wake actually has work to
     * replay: a monitor/delegation/background wake persists a durable item to `pending_queue.json`
     * then resumes with blank synthetic text, so a non-zero count means the resume must fall through
     * and drain it rather than flash a view-only resume that strands the item. Non-durable USER items
     * are excluded — they never persist/replay and an idle completed session never legitimately holds
     * one. Reuses the same [QueueSourceRegistry] durability predicate as [persist]/[clearNonDurable].
     */
    fun pendingDurableCount(): Int =
        synchronized(lock) { items.count { QueueSourceRegistry.policyFor(it.kind).durable } }

    /**
     * L7 — snapshot the pending DURABLE items (delegation/background/monitor) WITHOUT consuming them.
     * Parallels [pendingDurableCount]. The resume path peeks these to synthesize the wake ASYNC_EVENT
     * cards into the single hydration push (so an auto-wake renders its attribution cards LIVE, not
     * only on a later reopen), while the later [drainGrouped] still consumes the SAME items for the
     * preamble. Non-durable USER items are excluded (they never persist/replay). Returns a copy so the
     * caller can never mutate the backing list.
     */
    fun peekDurable(): List<QueuedMessage> =
        synchronized(lock) { items.filter { QueueSourceRegistry.policyFor(it.kind).durable } }

    fun remove(id: String): Boolean = synchronized(lock) {
        val removed = items.removeIf { it.id == id }
        if (removed) persist()
        removed
    }

    fun pendingIds(): List<String> = synchronized(lock) { items.map { it.id } }

    fun clear(ids: List<String>) = synchronized(lock) {
        val idSet = ids.toHashSet()
        if (items.removeIf { it.id in idSet }) persist()
    }

    /** Drop every pending item in one locked op (no `pendingIds()` round-trip). */
    fun clearAll() = synchronized(lock) {
        if (items.isNotEmpty()) {
            items.clear()
            persist()
        }
    }

    /** Sort by (timestamp asc, priority desc), group by kind in first-appearance order, frame, clear. */
    fun drainGrouped(): List<DrainGroup> = synchronized(lock) { drainGroupedLocked() }

    /** [drainGrouped] body — caller must already hold [lock] (shared with [drainGroupedOrClose]). */
    private fun drainGroupedLocked(): List<DrainGroup> {
        if (items.isEmpty()) return emptyList()
        val sorted = items.sortedWith(compareBy<QueuedMessage> { it.timestamp }.thenByDescending { it.priority })
        items.clear()
        persist()
        val byKind = LinkedHashMap<QueueSourceKind, MutableList<QueuedMessage>>()
        for (m in sorted) byKind.getOrPut(m.kind) { mutableListOf() }.add(m)
        return byKind.map { (kind, group) ->
            val policy = QueueSourceRegistry.policyFor(kind)
            DrainGroup(
                kind = kind,
                framedText = policy.frame(group),
                ids = group.map { it.id },
                resetsUserSilenceCounter = policy.resetsUserSilenceCounter,
                defersCompletion = policy.defersCompletion,
                items = group,
            )
        }
    }

    /** Persist only the durable subset (USER items stay in-memory). Caller holds [lock]. */
    private fun persist() {
        val p = persistence ?: return
        p.save(sessionId, items.filter { QueueSourceRegistry.policyFor(it.kind).durable })
    }
}
