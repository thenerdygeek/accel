import { describe, it, expect, beforeEach } from 'vitest';
import { useChatStore, MESSAGES_HARD_CAP } from '../stores/chatStore';
import type { UiMessage } from '../bridge/types';

/**
 * WA-T7 — the Virtuoso scroll key (S6) must be a pruning-stable session identity
 * held in the STORE, never re-derived from messages[0].ts. Once a session reaches
 * MESSAGES_HARD_CAP, every append front-prunes and prepends a FRESH SPILL marker
 * whose ts comes from uniqueTs() — a new value per call. If the scroll key tracked
 * messages[0].ts, it would change on every post-cap append → Virtuoso remounts per
 * message (height cache discarded, viewport yanked to top during streaming). These
 * tests pin that scrollSessionKey is captured once per logical session and survives
 * the cap-crossing prune storm.
 */
describe('chatStore — pruning-stable scrollSessionKey (S6/WA-T7)', () => {
  beforeEach(() => {
    useChatStore.getState().clearChat();
  });

  it('is null on a fresh cleared store', () => {
    expect(useChatStore.getState().scrollSessionKey).toBeNull();
  });

  it('captures the key once at startSession and keeps it stable across the MESSAGES_HARD_CAP prune storm', () => {
    const store = useChatStore.getState();
    store.startSession('first');

    const firstTs = useChatStore.getState().messages[0]!.ts;
    const keyAtStart = useChatStore.getState().scrollSessionKey;
    expect(typeof keyAtStart).toBe('string');
    expect(keyAtStart).toBe(String(firstTs));

    // Drive well past the cap so capMessages front-prunes and PREPENDS a fresh
    // SPILL marker (new uniqueTs ts) — the exact motion that used to churn the key.
    for (let i = 0; i < MESSAGES_HARD_CAP + 50; i++) {
      store.addUserMessage(`msg-${i}`);
    }
    const msgs = useChatStore.getState().messages;
    expect(msgs.length).toBe(MESSAGES_HARD_CAP);
    expect(msgs[0]!.say).toBe('SYSTEM'); // spill marker now at the head
    // messages[0].ts has changed (it's the fresh marker), but the scroll key must NOT.
    expect(msgs[0]!.ts).not.toBe(firstTs);
    expect(useChatStore.getState().scrollSessionKey).toBe(keyAtStart);

    // A few more post-cap appends: each re-prunes with a new marker ts — key frozen.
    store.addUserMessage('after-1');
    store.addUserMessage('after-2');
    expect(useChatStore.getState().scrollSessionKey).toBe(keyAtStart);
  });

  it('captures a stable key at hydration that survives subsequent appends', () => {
    const store = useChatStore.getState();
    const loaded: UiMessage[] = [
      { ts: 100, type: 'SAY', say: 'USER_MESSAGE', text: 'first' } as UiMessage,
      { ts: 200, type: 'SAY', say: 'TEXT', text: 'second' } as UiMessage,
    ];
    store.hydrateFromUiMessages(loaded);
    const keyAfterHydrate = useChatStore.getState().scrollSessionKey;
    expect(typeof keyAfterHydrate).toBe('string');

    // Push the resumed session past the cap; the frozen key must not move.
    for (let i = 0; i < MESSAGES_HARD_CAP + 25; i++) {
      store.addUserMessage(`more-${i}`);
    }
    expect(useChatStore.getState().messages.length).toBe(MESSAGES_HARD_CAP);
    expect(useChatStore.getState().scrollSessionKey).toBe(keyAfterHydrate);
  });

  it('resets the key to null on clearChat so a new chat does not restore the old scroll', () => {
    const store = useChatStore.getState();
    store.startSession('one');
    expect(useChatStore.getState().scrollSessionKey).not.toBeNull();
    store.clearChat();
    expect(useChatStore.getState().scrollSessionKey).toBeNull();
  });
});
