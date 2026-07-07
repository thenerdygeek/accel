/**
 * Bug 5b — `retryStatus` is the DURING-retries updating pill: ONE object updated in place
 * on every network retry attempt, NOT a new status bubble per attempt. This test pins:
 *   - N setRetryStatus pushes → ONE retryStatus (latest wins), zero extra `messages`.
 *   - a clean response (first streamed token) clears it (retry succeeded, loop continues).
 *   - session completion clears it (terminal).
 *   - showRetryButton clears it AND arms the distinct post-exhaustion Retry BUTTON.
 *   - clearChat / startSession reset it.
 */
import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest';
import { chatState, resetChatStore } from './chat-store-test-utils';

describe('chatStore — retryStatus single updating pill (Bug 5b)', () => {
  let fakeNow = 3_000_000;
  beforeEach(() => {
    vi.spyOn(Date, 'now').mockImplementation(() => ++fakeNow);
    resetChatStore();
  });
  afterEach(() => vi.restoreAllMocks());

  it('starts null', () => {
    expect(chatState().retryStatus).toBeNull();
  });

  it('N retry pushes update ONE pill in place — no status bubbles appended', () => {
    const before = chatState().messages.length;
    chatState().setRetryStatus({ attempt: 1, maxAttempts: 10, nextInSeconds: 1, reason: 'Network error' });
    chatState().setRetryStatus({ attempt: 2, maxAttempts: 10, nextInSeconds: 2, reason: 'Network error' });
    chatState().setRetryStatus({ attempt: 3, maxAttempts: 10, nextInSeconds: 4, reason: 'Network error' });

    // Exactly one pill, reflecting the LATEST attempt (in-place update, not append).
    expect(chatState().retryStatus).toEqual({
      attempt: 3,
      maxAttempts: 10,
      nextInSeconds: 4,
      reason: 'Network error',
    });
    // The old behavior appended a STATUS message per attempt — none should be added now.
    expect(chatState().messages.length).toBe(before);
  });

  it('a clean response (first streamed prose token) clears the pill', () => {
    chatState().setRetryStatus({ attempt: 2, maxAttempts: 10, nextInSeconds: 2 });
    chatState().appendToken('hello');
    expect(chatState().retryStatus).toBeNull();
  });

  it('native path: thinking-only response (first thinking delta, NO prose) clears the pill', () => {
    chatState().setRetryStatus({ attempt: 2, maxAttempts: 10, nextInSeconds: 2 });
    // Successful native retry begins with a thinking block and never emits prose.
    chatState().appendToThinking('let me reason about this');
    expect(chatState().retryStatus).toBeNull();
    // No prose token was appended.
    expect(chatState().streamingText).toBeNull();
  });

  it('native path: tool_use-only response (first tool call, NO prose/thinking) clears the pill', () => {
    chatState().setRetryStatus({ attempt: 3, maxAttempts: 10, nextInSeconds: 4 });
    chatState().addToolCall('tc-1', 'read_file', '{"path":"a.kt"}', 'RUNNING');
    expect(chatState().retryStatus).toBeNull();
  });

  it('native path: thinking + tool_use with NO prose token clears the pill immediately (Minor 1)', () => {
    chatState().setRetryStatus({ attempt: 4, maxAttempts: 10, nextInSeconds: 8, reason: 'Network error' });
    // Reproduce the exact native shape: thinking deltas, then a tool_use block,
    // never a prose (appendToken) token. Before the fix the pill lingered through
    // the whole tool-execution turn until completeSession.
    chatState().appendToThinking('first I will inspect the file');
    // Pill must already be gone at the FIRST thinking delta, not later.
    expect(chatState().retryStatus).toBeNull();
    chatState().appendToThinking(' then edit it');
    chatState().endThinking();
    chatState().addToolCall('tc-9', 'edit_file', '{"path":"a.kt"}', 'RUNNING');
    // Still clear; no appendToken was ever called this turn.
    expect(chatState().retryStatus).toBeNull();
    expect(chatState().streamingText).toBeNull();
  });

  it('completeSession clears the pill (terminal)', () => {
    chatState().setRetryStatus({ attempt: 5, maxAttempts: 10, nextInSeconds: 8 });
    chatState().completeSession({
      status: 'FAILED',
      tokensUsed: 0,
      durationMs: 0,
      iterations: 1,
      filesModified: [],
    });
    expect(chatState().retryStatus).toBeNull();
  });

  it('showRetryButton clears the during-retry pill and arms the DISTINCT retry button', () => {
    chatState().setRetryStatus({ attempt: 10, maxAttempts: 10, nextInSeconds: 30, reason: 'Server error' });
    chatState().showRetryButton('retry', 'Something went wrong');
    // The two never coexist: during-retry pill gone, post-exhaustion button armed.
    expect(chatState().retryStatus).toBeNull();
    expect(chatState().retryState).toEqual({ kind: 'retry', caption: 'Something went wrong' });
  });

  it('setRetryStatus(null) clears explicitly', () => {
    chatState().setRetryStatus({ attempt: 1, maxAttempts: 10, nextInSeconds: 1 });
    chatState().setRetryStatus(null);
    expect(chatState().retryStatus).toBeNull();
  });

  it('startSession resets the pill', () => {
    chatState().setRetryStatus({ attempt: 4, maxAttempts: 10, nextInSeconds: 8 });
    chatState().startSession('new task');
    expect(chatState().retryStatus).toBeNull();
  });

  it('clearChat resets the pill', () => {
    chatState().setRetryStatus({ attempt: 1, maxAttempts: 10, nextInSeconds: 1 });
    chatState().clearChat();
    expect(chatState().retryStatus).toBeNull();
  });
});
