/**
 * §19-C — preserve a minimum message viewport at short window heights.
 *
 * At ~85px tool-window height the composer+header+footer consumed 100% and the
 * message list collapsed to 0 (its App-column flex child had `min-h-0`). The fix
 * floors the message region with a `min-h-[…]` so the list always keeps a few
 * lines. This pins that the ChatView root carries a pixel floor rather than
 * `min-h-0` — while the INNER scroll wrapper keeps `min-h-0` so Virtuoso scrolls.
 */
import { describe, it, expect, beforeEach, afterEach } from 'vitest';
import { render, cleanup } from '@testing-library/react';
import { useChatStore } from '@/stores/chatStore';

// Virtuoso needs a real scroll model; a shim keeps ChatView mountable in jsdom.
vi.mock('react-virtuoso', () => ({
  Virtuoso: ({ totalCount, itemContent }: { totalCount: number; itemContent: (i: number) => React.ReactNode }) => (
    <div role="log">{Array.from({ length: totalCount }, (_, i) => itemContent(i))}</div>
  ),
}));

import { ChatView } from '@/components/chat/ChatView';

describe('§19-C minimum message viewport', () => {
  beforeEach(() => { useChatStore.getState().clearChat(); });
  afterEach(cleanup);

  it('the message region has a pixel min-height floor, not min-h-0', () => {
    const { container } = render(<ChatView />);
    const root = container.firstElementChild as HTMLElement;
    // Floors the region so it can't be squeezed to 0 by the composer/header/footer.
    expect(root.className).toMatch(/min-h-\[\d+px\]/);
    expect(root.className).not.toContain('min-h-0 flex');
    // The inner scroll wrapper still allows Virtuoso to shrink/scroll normally.
    const innerWrapper = root.querySelector('.min-h-0');
    expect(innerWrapper).not.toBeNull();
  });
});
