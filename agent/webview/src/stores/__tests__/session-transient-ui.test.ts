/**
 * Session lifecycle must not strand or leak transient interactive UI:
 *  #6     completeSession must flush an in-flight thinking block (not drop it).
 *  #2     completeSession must clear pendingApproval / questions.
 *  #12    hydrateFromUiMessages (resume) must clear pendingApproval / questions /
 *         queuedSteeringMessages so a previous live session doesn't bleed in.
 */
import { describe, it, expect, beforeEach } from 'vitest';
import { useChatStore } from '../chatStore';

beforeEach(() => {
  useChatStore.setState({
    messages: [],
    streamingText: null,
    streamingMsgTs: null,
    streamingThinkingText: null,
    streamingThinkingTs: null,
    activeToolCalls: new Map(),
    pendingApproval: null,
    pendingProcessInput: null,
    questions: null,
    activeQuestionIndex: 0,
    queuedSteeringMessages: [],
  } as never);
});

describe('completeSession', () => {
  it('#6 flushes an in-flight thinking block into a REASONING message', () => {
    useChatStore.setState({ streamingThinkingText: 'partial reasoning', streamingThinkingTs: 999 } as never);
    useChatStore.getState().completeSession({} as never);
    const msgs = useChatStore.getState().messages;
    expect(msgs.some(m => m.say === 'REASONING' && m.text === 'partial reasoning')).toBe(true);
    expect(useChatStore.getState().streamingThinkingText).toBeNull();
  });

  it('#2 clears a stale pending approval and question wizard', () => {
    useChatStore.setState({
      pendingApproval: { toolName: 'run_command', riskLevel: 'high' },
      questions: [{ id: 'q1', question: 'pick', options: [], multiSelect: false }],
      activeQuestionIndex: 0,
    } as never);
    useChatStore.getState().completeSession({} as never);
    expect(useChatStore.getState().pendingApproval).toBeNull();
    expect(useChatStore.getState().questions).toBeNull();
  });
});

describe('endStream', () => {
  it('#6 flushes a thinking block interrupted mid-stream (no closing tag)', () => {
    useChatStore.setState({ streamingText: null, streamingMsgTs: null, streamingThinkingText: 'half a thought', streamingThinkingTs: 555 } as never);
    useChatStore.getState().endStream();
    const msgs = useChatStore.getState().messages;
    expect(msgs.some(m => m.say === 'REASONING' && m.text === 'half a thought')).toBe(true);
    expect(useChatStore.getState().streamingThinkingText).toBeNull();
  });
});

describe('hydrateFromUiMessages (resume)', () => {
  it('#12 clears transient UI from the previous live session', () => {
    useChatStore.setState({
      pendingApproval: { toolName: 'edit_file', riskLevel: 'medium' },
      questions: [{ id: 'q1', question: 'pick', options: [], multiSelect: false }],
      queuedSteeringMessages: [{ id: 's1', text: 'later' }],
    } as never);
    useChatStore.getState().hydrateFromUiMessages([]);
    expect(useChatStore.getState().pendingApproval).toBeNull();
    expect(useChatStore.getState().questions).toBeNull();
    expect(useChatStore.getState().queuedSteeringMessages).toEqual([]);
  });
});

/**
 * Bug 3 — the chat-input disable/queue flags must self-heal on lifecycle
 * transitions. `busy`, `steeringMode`, `inputState.locked`, and
 * `compactionState.active` currently never reset on clearChat / resume, so a
 * stranded flag (e.g. a compaction that threw, a replay that never unlocked)
 * left the input permanently un-typeable AND survived new-chat and resume.
 */
describe('Bug 3 — lifecycle self-heal of input disable/queue flags', () => {
  const stranded = {
    busy: true,
    steeringMode: true,
    compactionState: { active: true, phase: 'summarizing' },
    inputState: { locked: true, mentions: [], model: 'claude-opus', modelFallbackReason: null, mode: 'agent' },
  } as never;

  it('clearChat resets busy, steeringMode, inputState.locked, and compactionState', () => {
    useChatStore.setState(stranded);
    useChatStore.getState().clearChat();
    const s = useChatStore.getState();
    expect(s.busy).toBe(false);
    expect(s.steeringMode).toBe(false);
    expect(s.compactionState).toEqual({ active: false, phase: '' });
    expect(s.inputState.locked).toBe(false);
  });

  it('clearChat preserves the selected model while unlocking the input', () => {
    useChatStore.setState(stranded);
    useChatStore.getState().clearChat();
    const s = useChatStore.getState();
    expect(s.inputState.locked).toBe(false);
    // Model selection persists across a new chat — only `locked` is reset.
    expect(s.inputState.model).toBe('claude-opus');
  });

  it('hydrateFromUiMessages (resume) resets all four disable/queue flags', () => {
    useChatStore.setState(stranded);
    useChatStore.getState().hydrateFromUiMessages([]);
    const s = useChatStore.getState();
    expect(s.busy).toBe(false);
    expect(s.steeringMode).toBe(false);
    expect(s.compactionState).toEqual({ active: false, phase: '' });
    expect(s.inputState.locked).toBe(false);
  });

  it('hydrateFromUiMessages preserves the selected model while unlocking the input', () => {
    useChatStore.setState(stranded);
    useChatStore.getState().hydrateFromUiMessages([]);
    expect(useChatStore.getState().inputState.model).toBe('claude-opus');
    expect(useChatStore.getState().inputState.locked).toBe(false);
  });

  it('hydrateFromUiMessages clears a stranded retryStatus (final-review must-fix)', () => {
    // A session resumed mid-retry-storm must not inherit the amber "Retrying (N/10)"
    // pill from the previously live session — the self-heal now resets retryStatus too.
    useChatStore.setState({
      ...(stranded as object),
      retryStatus: { attempt: 4, maxAttempts: 10, nextInSeconds: 3, reason: 'network' },
    } as never);
    useChatStore.getState().hydrateFromUiMessages([]);
    expect(useChatStore.getState().retryStatus).toBeNull();
  });
});

/**
 * Bug 3↔5 link — showRetryButton must ALSO clear `busy`. An error that surfaces
 * the post-exhaustion retry pill without a separate completeSession/setBusy(false)
 * left busy=true, which the old `busy && !steeringMode` gate turned into a
 * permanently dead input after a network error. The Bug-5b `retryStatus: null`
 * clear must be preserved.
 */
describe('showRetryButton (Bug 3↔5 link)', () => {
  it('clears busy AND retryStatus while arming the retry button', () => {
    useChatStore.setState({
      busy: true,
      retryStatus: { attempt: 3, maxAttempts: 10, nextInSeconds: 4, reason: 'network' },
      retryState: null,
    } as never);
    useChatStore.getState().showRetryButton('retry', 'Network error — tap to retry');
    const s = useChatStore.getState();
    expect(s.busy).toBe(false);                 // Bug 3 — input no longer stranded
    expect(s.retryStatus).toBeNull();           // Bug 5b — preserved
    expect(s.retryState).toEqual({ kind: 'retry', caption: 'Network error — tap to retry' });
  });
});

/**
 * L8 — the yellow fallback border (`inputState.modelFallbackReason`) must not stick across
 * session-lifecycle boundaries. A fallback brain is never persisted to settings, so a new chat,
 * a fresh task, a completed turn, and a resumed/viewed session all run on the preferred model —
 * the border must clear on each, mirroring the retryStatus clear (which only lived at some sites).
 * Previously the field cleared ONLY via setModelFallbackState(false), so a border set on an
 * automatic tier downgrade leaked into the next/reopened session.
 */
describe('L8 — fallback border clears at session boundaries', () => {
  const fellBack = {
    inputState: { locked: false, mentions: [], model: 'claude-sonnet', modelFallbackReason: 'Network error — falling back', mode: 'agent' },
  } as never;

  it('clearChat clears the fallback border', () => {
    useChatStore.setState(fellBack);
    useChatStore.getState().clearChat();
    expect(useChatStore.getState().inputState.modelFallbackReason).toBeNull();
  });

  it('startSession clears the fallback border while preserving the selected model', () => {
    useChatStore.setState(fellBack);
    useChatStore.getState().startSession('do a thing');
    const s = useChatStore.getState();
    expect(s.inputState.modelFallbackReason).toBeNull();
    expect(s.inputState.model).toBe('claude-sonnet'); // model selection survives; only the border clears
  });

  it('completeSession clears the fallback border when the turn (and its fallback brain) ends', () => {
    useChatStore.setState(fellBack);
    useChatStore.getState().completeSession({} as never);
    expect(useChatStore.getState().inputState.modelFallbackReason).toBeNull();
  });

  it('hydrateFromUiMessages (resume/view) does not inherit a stranded fallback border', () => {
    useChatStore.setState(fellBack);
    useChatStore.getState().hydrateFromUiMessages([]);
    expect(useChatStore.getState().inputState.modelFallbackReason).toBeNull();
  });
});
