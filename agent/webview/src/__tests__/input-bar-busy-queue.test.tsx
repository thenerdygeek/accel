/**
 * Bug 3 — the chat input must stay typeable during a running turn AND during
 * auto-compaction, and a Send in those states must ENQUEUE (never be dropped).
 *
 * This renders the real <InputBar/> and exercises the `disabled` predicate
 * (RichInput `contentEditable={!disabled}`), the `canSend` Send-button gate, and
 * the `handleSend` routing. The Kotlin side (AgentController) decides
 * enqueue-vs-new-task off `currentJob.isActive`, so from the webview's side the
 * ONE contract is: while `busy`/`compacting`, Send still calls
 * `kotlinBridge.sendMessage` (which Kotlin routes into the steering queue). Only
 * the brief replay `locked` state hard-blocks — everything else is typeable.
 *
 * Mocking mirrors input-bar-next-step-hint.integration.test.tsx.
 */
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, fireEvent, act } from '@testing-library/react';
import { useChatStore } from '@/stores/chatStore';

vi.mock('@/bridge/jcef-bridge', () => ({
  kotlinBridge: {
    sendMessage: vi.fn(),
    sendMessageWithMentions: vi.fn(),
    cancelTask: vi.fn(),
    newChat: vi.fn(),
    openSettings: vi.fn(),
  },
  isJcefEnvironment: () => false,
  preloadDiff2Html: () => Promise.resolve(),
  initBridge: () => {},
}));

// chatStore.sendMessage uses a relative dynamic import; pin the alias-mock too.
vi.mock('../bridge/jcef-bridge', () => ({
  kotlinBridge: {
    sendMessage: vi.fn(),
    sendMessageWithMentions: vi.fn(),
    cancelTask: vi.fn(),
    newChat: vi.fn(),
    openSettings: vi.fn(),
  },
  isJcefEnvironment: () => false,
  preloadDiff2Html: () => Promise.resolve(),
  initBridge: () => {},
}));

vi.mock('react-virtuoso', () => ({
  Virtuoso: ({ totalCount, itemContent }: { totalCount: number; itemContent: (i: number) => React.ReactNode }) => (
    <div role="log">
      {Array.from({ length: totalCount }, (_, i) => (
        <div key={i}>{itemContent(i)}</div>
      ))}
    </div>
  ),
}));

import { InputBar } from '@/components/input/InputBar';
import { kotlinBridge } from '@/bridge/jcef-bridge';

function getEditor(container: HTMLElement): HTMLDivElement {
  const el = container.querySelector('.rich-input') as HTMLDivElement | null;
  if (!el) throw new Error('rich-input editor not found in <InputBar>');
  return el;
}

function getSendButton(container: HTMLElement): HTMLButtonElement {
  const btn = container.querySelector('button[aria-label="Send (Enter)"]') as HTMLButtonElement | null;
  if (!btn) throw new Error('Send button not found in <InputBar>');
  return btn;
}

/** Seed text into the contenteditable and fire the input event so `hasText` (→ canSend) updates. */
function typeInto(editor: HTMLElement, text: string) {
  editor.textContent = text;
  fireEvent.input(editor);
}

function setFlags(partial: {
  busy?: boolean;
  steeringMode?: boolean;
  compacting?: boolean;
  locked?: boolean;
}) {
  const base = useChatStore.getState();
  useChatStore.setState({
    busy: partial.busy ?? false,
    steeringMode: partial.steeringMode ?? false,
    compactionState: { active: partial.compacting ?? false, phase: partial.compacting ? 'summarizing' : '' },
    inputState: { ...base.inputState, locked: partial.locked ?? false, model: 'claude-opus', mode: 'agent' },
  } as never);
}

/** Drain the dynamic import in chatStore.sendMessage. */
async function flushAsync() {
  await act(async () => {
    await Promise.resolve();
    await Promise.resolve();
  });
}

describe('Bug 3 — chat input stays typeable + queues while busy/compacting', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    useChatStore.getState().clearChat();
  });
  afterEach(() => {
    useChatStore.getState().clearChat();
  });

  it('busy && !steeringMode: input is typeable and Enter enqueues via sendMessage (NOT dropped)', async () => {
    // Delegated IDE-B / turn-start race: busy=true but steeringMode never set true.
    setFlags({ busy: true, steeringMode: false });
    const { container } = render(<InputBar />);
    const editor = getEditor(container);

    // Regression: old `disabled={... || (busy && !steeringMode)}` made this false.
    expect(editor.getAttribute('contenteditable')).toBe('true');

    typeInto(editor, 'steer this now');
    // Regression: old canSend `(!busy || steeringMode)` disabled the button here.
    expect(getSendButton(container).disabled).toBe(false);

    fireEvent.keyDown(editor, { key: 'Enter' });
    await flushAsync();

    // The OLD `handleSend` early-return `if (busy && !steeringMode) return;` dropped
    // this keystroke. It must now fall through to sendMessage → Kotlin enqueue.
    expect(kotlinBridge.sendMessage).toHaveBeenCalledTimes(1);
    expect(kotlinBridge.sendMessage).toHaveBeenCalledWith('steer this now');
  });

  it('busy && steeringMode: normal steering still enqueues (no regression)', async () => {
    setFlags({ busy: true, steeringMode: true });
    const { container } = render(<InputBar />);
    const editor = getEditor(container);
    expect(editor.getAttribute('contenteditable')).toBe('true');

    typeInto(editor, 'adjust the plan');
    fireEvent.keyDown(editor, { key: 'Enter' });
    await flushAsync();

    expect(kotlinBridge.sendMessage).toHaveBeenCalledTimes(1);
    expect(kotlinBridge.sendMessage).toHaveBeenCalledWith('adjust the plan');
  });

  it('compaction window: input typeable, Send enabled, Enter enqueues', async () => {
    // Auto-compaction fires mid-loop with no user action; busy stays true.
    setFlags({ busy: true, steeringMode: false, compacting: true });
    const { container } = render(<InputBar />);
    const editor = getEditor(container);

    expect(editor.getAttribute('contenteditable')).toBe('true');
    typeInto(editor, 'wait, do X instead');
    expect(getSendButton(container).disabled).toBe(false);

    fireEvent.keyDown(editor, { key: 'Enter' });
    await flushAsync();

    expect(kotlinBridge.sendMessage).toHaveBeenCalledTimes(1);
    expect(kotlinBridge.sendMessage).toHaveBeenCalledWith('wait, do X instead');
  });

  it('replay `locked`: input is hard-blocked and Send is a no-op (intentional, brief)', async () => {
    setFlags({ locked: true });
    const { container } = render(<InputBar />);
    const editor = getEditor(container);

    // The ONLY state that still disables the input.
    expect(editor.getAttribute('contenteditable')).toBe('false');
    typeInto(editor, 'try to type during replay');
    expect(getSendButton(container).disabled).toBe(true);

    fireEvent.keyDown(editor, { key: 'Enter' });
    await flushAsync();

    // handleSend early-returns on `locked` — the restore is not corrupted.
    expect(kotlinBridge.sendMessage).not.toHaveBeenCalled();
  });

  it('idle Send still starts a new task (route on busy: idle → sendMessage → executeTask)', async () => {
    setFlags({ busy: false, steeringMode: false });
    const { container } = render(<InputBar />);
    const editor = getEditor(container);

    expect(editor.getAttribute('contenteditable')).toBe('true');
    typeInto(editor, 'start a fresh task');
    expect(getSendButton(container).disabled).toBe(false);

    fireEvent.keyDown(editor, { key: 'Enter' });
    await flushAsync();

    expect(kotlinBridge.sendMessage).toHaveBeenCalledTimes(1);
    expect(kotlinBridge.sendMessage).toHaveBeenCalledWith('start a fresh task');
  });
});
