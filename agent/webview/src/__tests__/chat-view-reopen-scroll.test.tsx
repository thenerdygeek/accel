/**
 * §17 — reopening a session must not reset scroll to the top.
 *
 * S6's scrollStateCache/restoreStateFrom only restores scroll across a
 * within-app-session view toggle (a cached snapshot exists). A fresh History→Resume
 * reopen has NO cached snapshot, so Virtuoso defaulted to the top. The fix wires
 * `initialTopMostItemIndex={index:'LAST', align:'end'}` so a snapshot-less mount
 * lands at the newest message; when a snapshot IS present, `restoreStateFrom` still
 * wins (S6 unchanged).
 *
 * This pins the ChatView→MessageList→Virtuoso wiring (the actual scroll landing
 * needs a real scroll model and is smoke-verified in-IDE).
 */
import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest';
import { render, cleanup, screen } from '@testing-library/react';
import { useChatStore } from '@/stores/chatStore';

// Serialize the initial-position prop into a data attribute so the wiring can be
// asserted from the DOM (no real scroll model needed). Mirrors the Virtuoso shim
// used elsewhere in the suite.
vi.mock('react-virtuoso', () => ({
  Virtuoso: (props: any) => (
    <div
      role="log"
      data-initial-index={JSON.stringify(props.initialTopMostItemIndex)}
      data-has-restore={String('restoreStateFrom' in props)}
    />
  ),
}));

import { ChatView } from '@/components/chat/ChatView';

describe('§17 reopen lands at newest, not top', () => {
  beforeEach(() => { useChatStore.getState().clearChat(); });
  afterEach(cleanup);

  it('wires Virtuoso initialTopMostItemIndex to the last item, bottom-aligned', () => {
    render(<ChatView />);
    const log = screen.getByRole('log');
    expect(log.getAttribute('data-initial-index')).toBe(
      JSON.stringify({ index: 'LAST', align: 'end' }),
    );
  });

  it('still forwards restoreStateFrom so S6 view-toggle restore keeps priority', () => {
    render(<ChatView />);
    // A present-but-undefined snapshot here (no cache) is what lets a cached
    // snapshot, when it exists, override the bottom-landing on a view toggle.
    expect(screen.getByRole('log').getAttribute('data-has-restore')).toBe('true');
  });
});
