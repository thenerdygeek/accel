import type { StateSnapshot } from 'react-virtuoso';

/**
 * Per-session Virtuoso scroll-state cache (S6). Keyed by a stable session
 * identity (currently the first UI-message ts). Pure in-memory; reset on
 * clearChat/new session via `clear()`.
 */
export class ScrollStateCache {
  private map = new Map<string, StateSnapshot>();
  get(key: string): StateSnapshot | undefined { return this.map.get(key); }
  set(key: string, snap: StateSnapshot): void { this.map.set(key, snap); }
  clear(): void { this.map.clear(); }
}

/**
 * Shared singleton. ChatView reads/writes per-session snapshots against it, and
 * `chatStore.clearChat()` calls `.clear()` on it (Step 6b) so switching to a new
 * chat doesn't restore a prior session's scroll. Module-scope so it survives
 * ChatView re-renders/unmounts. The class is still exported for unit tests.
 */
export const scrollStateCache = new ScrollStateCache();
