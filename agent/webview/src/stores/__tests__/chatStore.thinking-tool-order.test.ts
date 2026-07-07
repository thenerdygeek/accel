import { describe, it, expect, beforeEach } from 'vitest';
import { useChatStore } from '../chatStore';

/**
 * Regression: thinking blocks, tool calls, and streaming text must render in
 * true emission order. Bug: `endThinking` committed a REASONING block into
 * `messages[]` immediately, while tool calls / streaming text sat in side
 * channels (`activeToolCalls` map / `streamingText`) that only drained later —
 * so anything emitted BETWEEN two thinking blocks rendered AFTER both.
 *
 * See: project_chat_file_document_attachments memory + the brainstorm finding
 * (chatStore.ts endThinking vs appendToken asymmetry).
 */
describe('chatStore — thinking / tool / text emission ordering', () => {
  beforeEach(() => {
    useChatStore.setState({
      messages: [],
      activeToolCalls: new Map(),
      toolOutputStreams: {},
      streamingText: null,
      streamingMsgTs: null,
      streamingThinkingText: null,
      streamingThinkingTs: null,
      retryStatus: null,
      sessionDelegatedRepo: null,
    } as never);
  });

  const order = () =>
    useChatStore
      .getState()
      .messages.filter(m => m.say === 'REASONING' || m.say === 'TOOL' || m.say === 'TEXT')
      .map(m =>
        m.say === 'TOOL'
          ? `TOOL:${m.toolCallData!.toolCallId}`
          : m.say === 'REASONING'
            ? `R:${m.text}`
            : `T:${m.text}`,
      );

  it('think → tool → think renders the tool BETWEEN the two thinking blocks', () => {
    const s = () => useChatStore.getState();
    s().appendToThinking('reasoning one');
    s().endThinking();
    s().addToolCall('A', 'read_file', '{}', 'COMPLETED');
    s().appendToThinking('reasoning two');
    s().endThinking();

    expect(order()).toEqual(['R:reasoning one', 'TOOL:A', 'R:reasoning two']);
  });

  it('think → text → think keeps the text BETWEEN the two thinking blocks', () => {
    const s = () => useChatStore.getState();
    s().appendToThinking('r1');
    s().endThinking();
    s().appendToken('hello text');
    s().appendToThinking('r2');
    s().endThinking();

    expect(order()).toEqual(['R:r1', 'T:hello text', 'R:r2']);
  });

  // ── Bug 2b — the native (Anthropic) path emits a thinking block AFTER a
  // tool_use within a turn. `appendToThinking` must drain the parked tool into
  // messages[] on its FIRST delta, so the live thinking bubble renders AFTER the
  // tool cards that preceded it — not 2nd/3rd-last. Discriminating: fails against
  // the pre-fix no-drain `appendToThinking`.

  it('appendToThinking after a tool_use commits the tool BEFORE the live thinking block', () => {
    const s = () => useChatStore.getState();
    // Native order: tool_use emitted first, parked in activeToolCalls.
    s().addToolCall('A', 'read_file', '{}', 'COMPLETED');
    expect(s().activeToolCalls.size).toBe(1);
    expect(order()).toEqual([]); // nothing committed yet

    // A thinking block now STARTS. It must drain the parked tool first.
    s().appendToThinking('post-tool reasoning');

    expect(s().activeToolCalls.size).toBe(0);                    // tool drained
    expect(order()).toEqual(['TOOL:A']);                         // tool committed to messages[]
    expect(s().streamingThinkingText).toBe('post-tool reasoning'); // thinking still live in the footer

    // Closing the block commits the REASONING AFTER the tool (endThinking's own
    // tool-drain is now a no-op — the tool already left the side channel).
    s().endThinking();
    expect(order()).toEqual(['TOOL:A', 'R:post-tool reasoning']);
  });

  it('appendToThinking after streaming prose commits the text BEFORE the live thinking block', () => {
    const s = () => useChatStore.getState();
    s().appendToken('prose first');
    expect(s().streamingText).toBe('prose first');
    expect(order()).toEqual([]); // parked, not committed

    s().appendToThinking('reasoning after prose');

    expect(s().streamingText).toBeNull();                       // text drained
    expect(order()).toEqual(['T:prose first']);                 // text committed first
    expect(s().streamingThinkingText).toBe('reasoning after prose');

    s().endThinking();
    expect(order()).toEqual(['T:prose first', 'R:reasoning after prose']);
  });

  it('completeSession persists tools-then-thinking when thinking is emitted after tools', () => {
    const s = () => useChatStore.getState();
    s().addToolCall('A', 'read_file', '{}', 'COMPLETED');
    // Thinking starts after the tool and the session ends mid-thinking (no
    // endThinking). Before Bug 2b the persisted record was thinking-then-tool
    // (completeSession's hard-coded thinking→text→tools flush over a still-parked
    // tool). After the fix the tool is already committed, so completeSession only
    // flushes the trailing thinking.
    s().appendToThinking('trailing reasoning');
    s().completeSession({
      status: 'COMPLETED',
      tokensUsed: 0,
      durationMs: 0,
      iterations: 0,
      filesModified: [],
    });

    expect(order()).toEqual(['TOOL:A', 'R:trailing reasoning']);
  });

  // ── Bug 5 regression guard — the guarded one-shot `retryStatus` clear must
  // survive the Bug 2b drain rewrite on BOTH the common and the drain paths.

  it('clears the retry pill on the first thinking delta (common path — nothing parked)', () => {
    const s = () => useChatStore.getState();
    useChatStore.setState({ retryStatus: { attempt: 2, maxAttempts: 10, nextInSeconds: 3 } } as never);
    s().appendToThinking('first');
    expect(s().retryStatus).toBeNull();
  });

  it('clears the retry pill on the first thinking delta even while draining a parked tool', () => {
    const s = () => useChatStore.getState();
    s().addToolCall('A', 'read_file', '{}', 'COMPLETED');
    useChatStore.setState({ retryStatus: { attempt: 4, maxAttempts: 10, nextInSeconds: 8 } } as never);
    s().appendToThinking('reasoning');
    expect(s().retryStatus).toBeNull();      // cleared on the drain path too
    expect(order()).toEqual(['TOOL:A']);     // and the tool was still drained
  });

  it('clears the retry pill on a tool call (addToolCall)', () => {
    const s = () => useChatStore.getState();
    useChatStore.setState({ retryStatus: { attempt: 3, maxAttempts: 10, nextInSeconds: 4 } } as never);
    s().addToolCall('A', 'read_file', '{}', 'COMPLETED');
    expect(s().retryStatus).toBeNull();
  });
});
