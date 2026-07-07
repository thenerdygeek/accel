/**
 * N3 — `updateToolCall` must not re-add a tool that was already drained/committed
 * into `messages[]`. A result arriving AFTER its tool call left the active chain
 * (e.g. the tool was drained on the next iteration's first token) used to fall
 * into `updateToolCall`'s create-new branch and re-enter `activeToolCalls`, so the
 * NEXT drain committed the SAME `toolCallId` a second time — a duplicate tool card
 * / React key collision. The committed card already carries a terminal status, so
 * a late update for a committed id is a no-op.
 *
 * Store invariant: a committed `toolCallId` never re-enters the active chain and
 * never commits twice.
 */
import { describe, it, expect, beforeEach } from 'vitest';
import { useChatStore } from '../chatStore';

beforeEach(() => {
  useChatStore.setState({
    messages: [],
    activeToolCalls: new Map(),
    toolOutputStreams: {},
    toolCallOpen: {},
    streamingText: null,
    streamingMsgTs: null,
    streamingThinkingText: null,
    streamingThinkingTs: null,
    sessionDelegatedRepo: null,
  } as never);
});

const toolMsgsFor = (id: string) =>
  useChatStore
    .getState()
    .messages.filter(m => m.say === 'TOOL' && m.toolCallData?.toolCallId === id);

describe('updateToolCall — committed-id no-op guard (N3)', () => {
  it('does not re-add a committed tool, so a late result cannot double-commit it', () => {
    const s = () => useChatStore.getState();

    // 1. Tool starts, then drains into messages[] (finalizeToolChain commits it).
    s().addToolCall('tc-1', 'read_file', '{}', 'RUNNING');
    s().finalizeToolChain();
    expect(s().activeToolCalls.size).toBe(0);
    expect(toolMsgsFor('tc-1')).toHaveLength(1);

    // 2. A LATE result for the same id arrives after the drain.
    s().updateToolCall('read_file', 'COMPLETED', 'done', 100, 'out', undefined, 'tc-1');

    // It must NOT re-enter the active chain …
    expect(s().activeToolCalls.has('tc-1')).toBe(false);
    expect(s().activeToolCalls.size).toBe(0);

    // … and a subsequent drain must not produce a second card.
    s().finalizeToolChain();
    expect(toolMsgsFor('tc-1')).toHaveLength(1);
  });

  it('still synthesizes an active entry for a genuinely unknown id (no committed match)', () => {
    const s = () => useChatStore.getState();
    s().updateToolCall('read_file', 'COMPLETED', 'done', 100, 'out', undefined, 'tc-unknown');
    expect(s().activeToolCalls.has('tc-unknown')).toBe(true);
  });

  it('updates an active tool in place when its id is still in the chain', () => {
    const s = () => useChatStore.getState();
    s().addToolCall('tc-2', 'read_file', '{}', 'RUNNING');
    s().updateToolCall('read_file', 'COMPLETED', 'done', 50, 'out', undefined, 'tc-2');
    const tc = s().activeToolCalls.get('tc-2')!;
    expect(tc.status).toBe('COMPLETED');
    expect(tc.result).toBe('done');
    expect(s().activeToolCalls.size).toBe(1);
  });
});
