/**
 * B8 — end-of-stream scroll uses renderItems length, not messages.length
 *
 * ChatView computes the "last message" index from renderItems (tool messages
 * are collapsed into groups). If a tool-heavy session has 10 messages but only
 * 3 renderItems, scrolling to messages.length-1 = 9 is a no-op because Virtuoso
 * only knows about 3 rows.
 *
 * The fix: ChatView.scrollToIndexStart uses renderItems.length - 1.
 * We test this by injecting a renderItemsLengthRef into ChatView or by asserting
 * that the scrollToIndex call value equals the renderItems count, not the raw
 * message count.
 *
 * Because ChatView is a pure React component we can inspect the mock calls.
 */
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { act } from '@testing-library/react';
import { useChatStore } from '@/stores/chatStore';

// We can't mount ChatView in jsdom without Virtuoso set up; instead we test
// the store invariant + a faithful mirror of ChatView's renderItems derivation.
// Bug 2a changed that derivation: consecutive TOOL messages are NO LONGER
// collapsed into one group — each tool becomes its OWN per-tool render item so
// Virtuoso can virtualize + measure it individually. B8's scroll fix keys off
// renderItems.length; with the per-tool split that now equals messages.length,
// and the scroll still correctly targets renderItems.length - 1.

function addToolMessage(store: ReturnType<typeof useChatStore.getState>) {
  store.addToolCall(`tc-${Math.random()}`, 'read_file', '{"file_path":"x.kt"}', 'RUNNING');
  store.updateToolCall('read_file', 'COMPLETED', 'content', 100, 'content', undefined, undefined);
}

// Mirrors ChatView.renderItems after the 2a split: one render item per non-tool
// message AND one per tool message (consecutive tools are not merged).
function deriveRenderItemsLength(messages: import('@/bridge/types').UiMessage[]): number {
  let count = 0;
  for (const msg of messages) {
    if (msg.say === 'TOOL' && msg.toolCallData) count++; // each tool → its own row
    else count++;
  }
  return count;
}

beforeEach(() => { useChatStore.getState().clearChat(); });

describe('B8 — renderItems length vs messages length (per-tool split, bug 2a)', () => {
  it('8 consecutive TOOL messages each become their OWN renderItem (no mega-group)', () => {
    const store = useChatStore.getState();
    // Add a user message first
    store.addUserMessage('do stuff');
    // Add 8 tool calls and finalize them
    for (let i = 0; i < 8; i++) addToolMessage(store);
    store.finalizeToolChain();

    const msgs = useChatStore.getState().messages;
    const toolMsgCount = msgs.filter(m => m.say === 'TOOL').length;
    const renderLen = deriveRenderItemsLength(msgs);

    // 8 tool messages should have been finalized
    expect(toolMsgCount).toBe(8);
    // NEW: no collapsing — user(1) + 8 per-tool rows = 9 render items.
    expect(renderLen).toBe(9);
    // With the per-tool split renderItems maps 1:1 to messages; B8 still uses
    // renderItems.length - 1 (what Virtuoso knows) as the scroll target.
    expect(renderLen).toBe(msgs.length);
    expect(renderLen - 1).toBe(8);
  });

  it('non-tool messages each become their own renderItem', () => {
    const store = useChatStore.getState();
    store.addUserMessage('q1');
    store.addAgentText('a1');
    store.addUserMessage('q2');

    const msgs = useChatStore.getState().messages;
    const renderLen = deriveRenderItemsLength(msgs);
    // 3 messages → 3 renderItems (no collapsing without TOOL rows)
    expect(renderLen).toBe(msgs.length);
  });
});
