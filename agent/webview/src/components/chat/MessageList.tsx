import { forwardRef, useImperativeHandle, useMemo, useRef, type ComponentType, type ReactNode } from 'react';
import { Virtuoso, type ItemProps, type VirtuosoHandle, type ContextProp } from 'react-virtuoso';
import { cn } from '@/lib/utils';

export interface MessageListHandle {
  scrollToBottom(): void;
  scrollToIndexStart(index: number): void;
}

interface MessageListProps {
  count: number;
  renderItem: (index: number) => ReactNode;
  /**
   * Trailing component rendered at the bottom of the scrolling region,
   * after the last virtualized item. Must be a stable component reference
   * (defined at module scope or wrapped in `memo`) — Virtuoso mounts it
   * once and does not reliably forward fresh props through its urx store
   * under high-frequency updates. Subscribe to your application state
   * directly inside the component.
   */
  Footer?: ComponentType;
  /** Fires with `true` when the viewport reaches the bottom, `false` when the user scrolls up. */
  atBottomChange?: (atBottom: boolean) => void;
  /** aria-label for the scrolling region. */
  ariaLabel?: string;
  /**
   * Stable identity per item. Without it Virtuoso cannot keep its measured-height
   * cache across the chat's frequent re-renders (streaming tokens, tool updates),
   * so it re-estimates total height on every change and the scrollbar thumb drifts
   * away from the cursor while dragging. Keys MUST be stable per logical item.
   */
  computeItemKey?: (index: number) => string | number;
  /**
   * Optional per-row bottom-spacing override. Returns a Tailwind class applied
   * in place of the default `pb-3` (12px). Used to tighten the gap between
   * consecutive rows that belong to the same tool-call chain (`pb-1`) so a
   * chain split across virtualized per-tool rows still reads as one grouped
   * set. Spacing MUST be expressed as PADDING (inside the item) — never a
   * margin between items — because Virtuoso's ResizeObserver measures the
   * item's border-box height and ignores margins, which would drift the
   * scrollbar thumb away from the cursor.
   */
  itemClassName?: (index: number) => string | undefined;
  /** Stable identity of the session whose messages are shown. Remounting the
   *  Virtuoso on change lets `initialState` restore that session's scroll. */
  sessionKey?: string;
  /** Snapshot to restore for the current `sessionKey` (from ScrollStateCache). */
  initialState?: import('react-virtuoso').StateSnapshot;
  /**
   * Where to position the list on initial mount when there is NO `initialState`
   * snapshot to restore — e.g. a freshly reopened session, which otherwise lands
   * at the top (§17). Ignored once `restoreStateFrom` has a snapshot (S6's
   * within-session view-toggle restore still wins).
   */
  initialTopMostItemIndex?: import('react-virtuoso').IndexLocationWithAlign | number;
  /** Fires with the latest snapshot when scrolling settles, so the caller can
   *  cache it under the current `sessionKey`. */
  onStateCapture?: (snap: import('react-virtuoso').StateSnapshot) => void;
}

/**
 * Readable max-width for the chat conversation column (§19-A). Applied to each
 * message row (ItemContainer) AND the trailing ChatFooter (see ChatFooter.tsx) so
 * prose, code blocks, cards, and streaming content share one centered, bounded
 * reading measure — instead of running edge-to-edge on wide/ultrawide windows.
 * The App-level top bar / stats bar / input stay full-width (they render outside
 * MessageList). A MAX, not a fixed width: narrow windows are unaffected.
 */
export const CHAT_CONTENT_COLUMN = 'mx-auto w-full max-w-[52rem]';

// Context forwarded to every Virtuoso slot so the per-item wrapper can ask the
// caller for a row's bottom-spacing class without MessageList knowing anything
// about tool-call chains.
interface ItemContext {
  itemClassName?: (index: number) => string | undefined;
}

// Per-item wrapper. Restores the `px-4` horizontal gutter and the inter-item
// bottom spacing that the pre-virtualization `<ChatContainerContent>` provided,
// and caps the row at the readable content width (exported for the width
// contract test). Spacing defaults to `pb-3` (12px); a row may tighten it (e.g.
// `pb-1`) via the caller-supplied `itemClassName` threaded through Virtuoso's
// `context`. It is PADDING inside the measured element, so Virtuoso's height
// stays accurate.
export function ItemContainer({ children, context, ...props }: ItemProps<unknown> & ContextProp<ItemContext | undefined>) {
  const spacing = context?.itemClassName?.(props['data-item-index']) ?? 'pb-3';
  return (
    <div {...props} className={cn(CHAT_CONTENT_COLUMN, 'px-4', spacing)}>
      {children}
    </div>
  );
}

// 12px spacer above the first item — replaces the old `py-3` top padding.
function HeaderSpacer() {
  return <div className="h-3" />;
}

const BASE_COMPONENTS = {
  Item: ItemContainer,
  Header: HeaderSpacer,
};

export const MessageList = forwardRef<MessageListHandle, MessageListProps>(function MessageList(
  { count, renderItem, Footer, atBottomChange, ariaLabel, computeItemKey, itemClassName, sessionKey, initialState, initialTopMostItemIndex, onStateCapture },
  ref,
) {
  const virtuosoRef = useRef<VirtuosoHandle>(null);

  useImperativeHandle(ref, () => ({
    scrollToBottom() {
      const v = virtuosoRef.current;
      if (!v) return;
      // Tall code blocks first render as ~60px Shiki skeletons, then grow to
      // 400–800px once highlighting resolves. A single `scrollToIndex` positions
      // from Virtuoso's STALE cached heights and stops short (parking at the
      // first/second code block). Re-issue the LAST-item scroll across the next
      // two animation frames so it re-measures against the now-settled heights
      // and reaches the true bottom.
      //
      // `behavior:'smooth'` is intentionally dropped: its animation raced the
      // height changes and produced the mid-stream JUMP.
      //
      // `autoscrollToBottom()` is deliberately NOT used here — in this
      // react-virtuoso version it only re-sticks to the bottom after a
      // SIZE_INCREASE while the viewport was ALREADY at the bottom, so it is a
      // no-op once the user has scrolled up (i.e. exactly when this chevron is
      // visible). `scrollToIndex` works regardless of scroll position.
      const toBottom = () => v.scrollToIndex({ index: 'LAST', align: 'end' });
      toBottom();
      requestAnimationFrame(() => {
        toBottom();
        requestAnimationFrame(toBottom);
      });
    },
    scrollToIndexStart(index: number) {
      virtuosoRef.current?.scrollToIndex({
        index,
        align: 'start',
        behavior: 'smooth',
      });
    },
  }), []);

  // Virtuoso's Footer slot is typed `ComponentType<ContextProp<Context>>`,
  // but our consumers pass parameter-less components. Wrap in an adapter
  // that swallows Virtuoso's context prop. The adapter identity is stable
  // per Footer, so Virtuoso never remounts the slot during a session.
  const components = useMemo(() => {
    if (!Footer) return BASE_COMPONENTS;
    const FooterAdapter = () => <Footer />;
    return { ...BASE_COMPONENTS, Footer: FooterAdapter };
  }, [Footer]);

  // Stable context identity per `itemClassName` so passing it to Virtuoso does
  // not re-render items beyond the churn `itemContent`/`computeItemKey` already
  // cause on each message change.
  const context = useMemo<ItemContext>(() => ({ itemClassName }), [itemClassName]);

  return (
    <Virtuoso
      key={sessionKey ?? 'default'}
      ref={virtuosoRef}
      restoreStateFrom={initialState}
      initialTopMostItemIndex={initialTopMostItemIndex}
      isScrolling={(scrolling) => {
        if (!scrolling && onStateCapture) {
          virtuosoRef.current?.getState((snap) => onStateCapture(snap));
        }
      }}
      className="flex-1 min-h-0"
      role="log"
      aria-live="polite"
      aria-label={ariaLabel ?? 'Agent chat messages'}
      totalCount={count}
      itemContent={renderItem}
      computeItemKey={computeItemKey}
      context={context}
      // Initial height estimate for rows Virtuoso hasn't measured yet. Lowered
      // from 96 → 72 because splitting long tool chains into per-tool rows
      // (bug 2a) made short collapsed tool rows (~32px) and status lines (~20px)
      // the common unmeasured row, so 72 tracks the real distribution better and
      // shrinks the estimate error a fast thumb-drag lands on (bug 2c).
      defaultItemHeight={72}
      followOutput="auto"
      atBottomThreshold={120}
      atBottomStateChange={atBottomChange}
      // Wider overscan (was 400) so a fast thumb-drag is far more likely to land
      // on rows Virtuoso has ALREADY rendered + measured (whose true height it
      // knows) instead of never-seen rows sized from the coarse estimate above
      // — the fast-scroll drift in bug 2c. Post-2a-split each extra mounted row
      // is a cheap collapsed tool/status row, so the wider band is affordable.
      increaseViewportBy={{ top: 800, bottom: 800 }}
      components={components}
    />
  );
});
