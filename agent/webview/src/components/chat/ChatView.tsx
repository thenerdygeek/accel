import { memo, useCallback, useRef, useEffect, useState, useMemo } from 'react';
import { useChatStore } from '@/stores/chatStore';
import { AgentMessage, AnsweredQuestionsCard } from './AgentMessage';
import { ChatFooter } from './ChatFooter';
import { ErrorBoundary } from './ErrorBoundary';
import { ToolCallChain, ToolChainRow } from '@/components/agent/ToolCallChain';
import { SubAgentView } from '@/components/agent/SubAgentView';
import { CompactionMarker } from '@/components/agent/CompactionMarker';
import { CompactionOverlay } from '@/components/agent/CompactionOverlay';
import { ArtifactRenderer } from '@/components/rich/ArtifactRenderer';
import { ThinkingView } from '@/components/agent/ThinkingView';
import { CompletionCard } from '@/components/agent/CompletionCard';
import { PlanSummaryCard } from '@/components/agent/PlanSummaryCard';
import {
  DelegationQuestionCard,
  DelegationAnswerCard,
  DelegationResultCard,
} from '@/components/agent/DelegationConversationCards';
import { AsyncEventCard } from '@/components/agent/AsyncEventCard';
import type { UiMessage, ToolCall, Plan } from '@/bridge/types';
import { MessageList, type MessageListHandle } from '@/components/chat/MessageList';
import { ScrollButton } from '@/components/ui/prompt-kit/scroll-button';
import { scrollStateCache } from '@/lib/scrollStateCache';
import type { StateSnapshot, IndexLocationWithAlign } from 'react-virtuoso';

// §17: when a session is (re)opened and there is no cached scroll snapshot to
// restore, land at the newest message (the conclusion of a completed conversation
// or the live tail of a resumed one) instead of Virtuoso's default top. Ignored
// once `restoreStateFrom` has a snapshot, so S6's within-session view-toggle
// restore is unchanged. Module scope keeps the identity stable across renders.
const REOPEN_AT_BOTTOM: IndexLocationWithAlign = { index: 'LAST', align: 'end' };

export const ChatView = memo(function ChatView() {
  const messages = useChatStore(s => s.messages);
  // P2-14: subscribe to a boolean instead of the full streamingText string so
  // this effect only fires when streaming starts/stops, not per token.
  const isStreamingBool = useChatStore(s => s.streamingText != null);
  const editorTabMode = useChatStore(s => s.editorTabMode);

  const messageListRef = useRef<MessageListHandle>(null);
  const wasStreamingRef = useRef(false);
  const [isAtBottom, setIsAtBottom] = useState(true);

  // When streaming ends on a tall response, scroll to its TOP so the user can
  // read from the start instead of landing at the bottom. The just-finalized
  // message is at renderItems.length-1 (each message — tool or otherwise — now
  // maps to exactly one render item, so this tracks messages.length too).
  // B8: track renderItems length via a ref so the scroll effect can read it
  // without adding renderItems to the effect's dependency array (which would
  // re-run on every message, defeating the streaming-end-only trigger).
  // Declared here (before renderItems useMemo) to keep hooks in stable order;
  // updated immediately after the useMemo below.
  const renderItemsLengthRef = useRef(0);

  useEffect(() => {
    const isStreaming = isStreamingBool;
    const wasStreaming = wasStreamingRef.current;
    wasStreamingRef.current = isStreaming;
    if (!wasStreaming || isStreaming) return;

    // B8: use the renderItems count (what Virtuoso knows about), not raw messages
    const lastIndex = renderItemsLengthRef.current - 1;
    if (lastIndex < 0) return;

    // Defer one frame so Virtuoso has materialized the now-finalized item.
    const raf = requestAnimationFrame(() => {
      const scroller = document.querySelector('[role="log"]');
      const item = document.querySelector(`[data-item-index="${lastIndex}"]`);
      if (!scroller || !(item instanceof HTMLElement)) return;
      const viewportHeight = scroller.clientHeight || window.innerHeight;
      if (item.offsetHeight > viewportHeight * 0.6) {
        messageListRef.current?.scrollToIndexStart(lastIndex);
      }
    });
    return () => cancelAnimationFrame(raf);
  }, [isStreamingBool]);

  // Split consecutive TOOL messages into PER-TOOL render items so each tool
  // becomes its own Virtuoso row — individually virtualized and height-measured.
  // Collapsing a long back-to-back tool run into ONE toolGroup row (the old
  // behavior) produced a single always-mounted mega-row, taller than the
  // viewport, that permanently intersected the overscan and defeated
  // virtualization — the long-chat lag (bug 2a).
  // P1-13: each ToolCall object is derived HERE (inside the useMemo) so its
  // identity is stable while messages[] is stable — renderItem's useCallback
  // sees the same reference and ToolChainRow/ToolCallItem memo can bail out.
  // `isLastInGroup` carries the chain grouping so the split rows still read as
  // one visual chain (tight inter-row spacing via itemClassName below).
  type RenderItem = { kind: 'message'; msg: UiMessage; idx: number }
                  | { kind: 'toolItem'; toolCall: ToolCall; isLastInGroup: boolean };

  const renderItems: RenderItem[] = useMemo(() => {
    const result: RenderItem[] = [];
    let toolBuffer: UiMessage[] = [];

    const flushTools = () => {
      if (toolBuffer.length === 0) return;
      const lastPos = toolBuffer.length - 1;
      toolBuffer.forEach((t, gi) => {
        const toolCall: ToolCall = {
          id: t.toolCallData!.toolCallId,
          name: t.toolCallData!.toolName,
          args: t.toolCallData!.args ?? '',
          status: (t.toolCallData!.status as ToolCall['status']) ?? 'COMPLETED',
          result: t.toolCallData!.result,
          output: t.toolCallData!.output,
          durationMs: t.toolCallData!.durationMs,
          diff: t.toolCallData!.diff,
          imageRefs: t.toolCallData!.imageRefs,
        };
        result.push({
          kind: 'toolItem',
          toolCall,
          isLastInGroup: gi === lastPos,
        });
      });
      toolBuffer = [];
    };

    for (let i = 0; i < messages.length; i++) {
      const msg = messages[i]!;
      if (msg.say === 'TOOL' && msg.toolCallData) {
        toolBuffer.push(msg);
      } else {
        flushTools();
        result.push({ kind: 'message', msg, idx: i });
      }
    }
    flushTools();
    return result;
  }, [messages]);

  // B8: keep the ref in sync so the scroll effect reads the post-useMemo value.
  renderItemsLengthRef.current = renderItems.length;

  const renderItem = useCallback((index: number) => {
    const item = renderItems[index];
    if (!item) return null;

    if (item.kind === 'toolItem') {
      // Per-tool row (bug 2a): ONE tool per Virtuoso row so long chains
      // virtualize instead of mounting one giant always-mounted row. The
      // ToolCall identity is stable (derived in renderItems) so
      // ToolChainRow/ToolCallItem memo bail out. Keyed on the stable, unique
      // toolCallId so Virtuoso keeps this row's measured height across churn.
      return (
        <ErrorBoundary key={`toolrow-${item.toolCall.id}`}>
          <ToolChainRow toolCall={item.toolCall} />
        </ErrorBoundary>
      );
    }

    const msg = item.msg;
    const idx = item.idx;
    const key = `msg-${msg.ts}-${idx}`;

    if (msg.say === 'COMPACTION_MARKER' && msg.compactionMarker) {
      return (
        <ErrorBoundary key={key}>
          <CompactionMarker payload={msg.compactionMarker} />
        </ErrorBoundary>
      );
    }

    if (msg.say === 'SUBAGENT_STARTED' || msg.say === 'SUBAGENT_PROGRESS' || msg.say === 'SUBAGENT_COMPLETED') {
      // P0-3 / P2-13: SubAgentView subscribes to its own subAgentStreams[agentId]
      // slice directly for live streaming data. ChatView only needs the committed
      // subagentData from messages[] — no activeSubAgents Map needed here.
      const subAgentState = msg.subagentData;
      if (!subAgentState) return null;
      return (
        <ErrorBoundary key={key}>
          <SubAgentView subAgent={subAgentState} />
        </ErrorBoundary>
      );
    }

    if (msg.say === 'DELEGATION_CARD' && msg.delegationCardData) {
      const d = msg.delegationCardData;
      return (
        <ErrorBoundary key={key}>
          {d.kind === 'ASKED' ? (
            <DelegationQuestionCard data={d} />
          ) : d.kind === 'ANSWERED' ? (
            <DelegationAnswerCard data={d} />
          ) : (
            <DelegationResultCard data={d} />
          )}
        </ErrorBoundary>
      );
    }

    if (msg.say === 'ASYNC_EVENT' && msg.asyncEventData) {
      return (
        <ErrorBoundary key={key}>
          <AsyncEventCard data={msg.asyncEventData} />
        </ErrorBoundary>
      );
    }

    if (msg.say === 'ARTIFACT_RESULT' && msg.text) {
      return (
        <ErrorBoundary key={key}>
          <ArtifactRenderer source={msg.text} title="Artifact" renderId={msg.artifactId} />
        </ErrorBoundary>
      );
    }

    if (msg.say === 'REASONING') {
      return (
        <ErrorBoundary key={key}>
          <ThinkingView content={msg.text ?? ''} isStreaming={false} durationMs={msg.thinkingDurationMs} />
        </ErrorBoundary>
      );
    }

    if (msg.ask === 'COMPLETION_RESULT') {
      return (
        <ErrorBoundary key={key}>
          <CompletionCard data={msg.completionData ?? { kind: 'done' as const, result: msg.text ?? '' }} />
        </ErrorBoundary>
      );
    }

    if (msg.ask === 'APPROVAL_GATE' && msg.approvalData) {
      const toolCalls: ToolCall[] = [{
        id: msg.approvalData.toolName,
        name: msg.approvalData.toolName,
        args: msg.approvalData.toolInput,
        status: msg.approvalData.status === 'APPROVED' ? 'COMPLETED'
              : msg.approvalData.status === 'REJECTED' ? 'ERROR'
              : 'PENDING',
        diff: msg.approvalData.diffPreview,
      }];
      return (
        <ErrorBoundary key={key}>
          <ToolCallChain toolCalls={toolCalls} />
        </ErrorBoundary>
      );
    }

    if (msg.ask === 'QUESTION_WIZARD' && msg.questionData?.status === 'COMPLETED') {
      const questions = msg.questionData.questions.map((q, qi) => ({
        id: String(qi),
        text: q.text,
        type: 'single-select' as const,
        options: q.options.map(o => ({ label: o })),
        answer: msg.questionData?.answers?.[qi],
      }));
      return (
        <ErrorBoundary key={key}>
          <AnsweredQuestionsCard questions={questions} />
        </ErrorBoundary>
      );
    }

    if (msg.say === 'ERROR' || msg.say === 'STATUS' || msg.say === 'CONTEXT_COMPRESSED' ||
        msg.say === 'MEMORY_SAVED' || msg.say === 'STEERING_RECEIVED') {
      return (
        <div key={key} className="px-1 py-0.5 text-[11px]" style={{ color: 'var(--fg-muted, #888)' }}>
          {msg.text}
        </div>
      );
    }

    if (msg.ask === 'RESUME_TASK' || msg.ask === 'RESUME_COMPLETED_TASK') {
      return (
        <div key={key} className="px-1 py-0.5 text-[11px]" style={{ color: 'var(--fg-muted, #888)' }}>
          {msg.text || 'Session resumed'}
        </div>
      );
    }

    if (msg.ask === 'FOLLOWUP') {
      return (
        <ErrorBoundary key={key}>
          <AgentMessage message={msg} />
        </ErrorBoundary>
      );
    }

    // Plan updates render inline as a snapshot so they appear in chronological
    // order on resume. The live interactive plan lives in ChatFooter.
    if (msg.say === 'PLAN_UPDATE' && msg.planData) {
      const pd = msg.planData;
      const inlinePlan: Plan = {
        title: 'Plan',
        approved: pd.status === 'APPROVED' || pd.status === 'EXECUTING',
      };
      return (
        <ErrorBoundary key={key}>
          {!inlinePlan.approved && <PlanSummaryCard plan={inlinePlan} />}
        </ErrorBoundary>
      );
    }

    if (msg.say === 'USER_MESSAGE' || msg.say === 'TEXT') {
      return (
        <ErrorBoundary key={key}>
          <AgentMessage message={msg} />
        </ErrorBoundary>
      );
    }

    if (msg.text) {
      return (
        <ErrorBoundary key={key}>
          <AgentMessage message={msg} />
        </ErrorBoundary>
      );
    }

    return null;
  // P2-13: activeSubAgents removed from deps — SubAgentView subscribes to the
  // side-channel directly so ChatView doesn't need the full Map selector.
  }, [renderItems]);

  // Stable identity per row so Virtuoso keeps its measured-height cache across
  // re-renders (keeps the scrollbar thumb tracking the cursor while dragging).
  // Messages key on their unique ts; a per-tool row keys on its stable, unique
  // toolCallId (unlike an index, which shifts as rows are added/removed). The
  // per-session pruning-stability lives at the Virtuoso `key={sessionKey}` level
  // (MessageList remount), so this key stays purely per-row.
  const computeItemKey = useCallback((index: number) => {
    const item = renderItems[index];
    if (!item) return index;
    return item.kind === 'message' ? `m-${item.msg.ts}` : `t-${item.toolCall.id}`;
  }, [renderItems]);

  // Per-row bottom spacing: tools within the SAME chain sit tight (`pb-1` ≈ the
  // old `space-y-1`) so a chain split across per-tool rows still reads as one
  // grouped set; the last tool in a group and every non-tool row keep the
  // default 12px (`pb-3`). Padding-based (inside the row) so Virtuoso's height
  // measurement stays accurate — see MessageList.itemClassName.
  const itemClassName = useCallback((index: number) => {
    const item = renderItems[index];
    if (item?.kind === 'toolItem' && !item.isLastInGroup) return 'pb-1';
    return undefined;
  }, [renderItems]);

  // S6/WA-T7: per-session scroll restore keyed on a pruning-stable identity held
  // in the store (scrollSessionKey), NOT re-derived from renderItems[0].ts. Once
  // a session hits MESSAGES_HARD_CAP, capMessages prepends a fresh SPILL marker
  // per append, so messages[0].ts churns — deriving the key here would remount
  // Virtuoso on every message (height cache lost, viewport yanked to top during
  // streaming). The store captures the key once per logical session; the 'live'
  // fallback is a stable constant for the brief pre-startSession empty window
  // (nothing to restore then), never a per-render re-derivation.
  const sessionKey = useChatStore(s => s.scrollSessionKey) ?? 'live';
  const captureState = useCallback((snap: StateSnapshot) => {
    scrollStateCache.set(sessionKey, snap);
  }, [sessionKey]);

  // Editor-tab mode: bypass Virtuoso so the single block isn't capped at its
  // natural content height. We render every item in a flex column where the
  // last one — the visualization — gets `flex-1` and absorbs all remaining
  // height. This is what lets the artifact iframe / mermaid SVG / etc. fill
  // the editor pane like a webpage.
  if (editorTabMode) {
    return (
      <div className="relative flex-1 min-h-0 flex flex-col">
        {renderItems.map((item, i) => (
          <div
            key={item.kind === 'message' ? `m-${item.msg.ts}` : `t-${item.toolCall.id}`}
            // Same per-tool tight-grouping spacing as the virtualized path; the
            // last item keeps flex-1 so a trailing visualization fills the pane.
            className={i === renderItems.length - 1 ? 'flex-1 min-h-0 flex flex-col' : itemClassName(i)}
          >
            {renderItem(i)}
          </div>
        ))}
      </div>
    );
  }

  return (
    // §19-C: floor the message region so a very short tool-window height (~85px,
    // composer+header+footer eating 100%) can't swallow the list entirely. This is
    // the App-column flex child, so the floor is what resists the collapse; the
    // inner scroll wrapper keeps `min-h-0` so Virtuoso still scrolls normally. A
    // MAX-effect floor, not a fixed height — normal/tall windows are unaffected.
    <div className="relative flex-1 min-h-[80px] flex flex-col">
      <CompactionOverlay />
      <div className="relative flex-1 min-h-0">
        <MessageList
          ref={messageListRef}
          count={renderItems.length}
          renderItem={renderItem}
          computeItemKey={computeItemKey}
          itemClassName={itemClassName}
          Footer={ChatFooter}
          atBottomChange={setIsAtBottom}
          ariaLabel="Agent chat messages"
          sessionKey={sessionKey}
          initialState={scrollStateCache.get(sessionKey)}
          initialTopMostItemIndex={REOPEN_AT_BOTTOM}
          onStateCapture={captureState}
        />
        <div className="absolute bottom-4 left-1/2 -translate-x-1/2 z-10">
          <ScrollButton
            atBottom={isAtBottom}
            onClick={() => messageListRef.current?.scrollToBottom()}
          />
        </div>
      </div>
    </div>
  );
});
