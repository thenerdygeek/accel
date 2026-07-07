import { useState, useCallback, useEffect, useRef } from 'react';

interface UseDropdownKeyboardOptions<T> {
  items: T[];
  onSelect: (item: T) => void;
  onDismiss: () => void;
  isOpen: boolean;
  /**
   * True while results for the current query are still in-flight (debounce +
   * async bridge round-trip). When set, an Enter/Tab with zero items is
   * *swallowed* instead of dismissing + submitting — so a fast typist can't
   * send the message during the empty window before results land. The user can
   * press Enter again once results arrive. Defaults to false (legacy behavior).
   */
  loading?: boolean;
  /**
   * Called on Enter/Tab when the list is empty, BEFORE the loading/dismiss
   * fallbacks. Lets the parent eagerly confirm a locally well-formed entry that
   * doesn't need the async list (e.g. chip a typed `#KEY-123`). Return true if
   * it handled the key (the event is then swallowed); false to fall through to
   * the loading/dismiss logic. Optional — absent means "no eager confirm".
   */
  onEmptyConfirm?: () => boolean;
  /**
   * When supplied, selection resets to the top only when THIS value changes (or
   * the dropdown re-opens) — typically the trigger query. This stops an async
   * result refresh for the SAME query from discarding the user's arrow-key
   * movement. A shrinking list is still clamped into range regardless. When
   * omitted, only open/close resets selection (the list is kept in-range by the
   * clamp effect).
   */
  resetKey?: unknown;
}

/**
 * Hook for keyboard navigation in autocomplete dropdown lists.
 * Manages selectedIndex and a keyDown handler to wire into the parent input.
 *
 * Features:
 * - ArrowUp/Down navigates with wrap-around
 * - Enter selects highlighted item
 * - Tab also selects (like VS Code autocomplete)
 * - Escape dismisses without selecting
 * - Auto-scrolls highlighted item into view
 * - Mouse hover also updates highlight (onMouseEnter)
 * - Resets to 0 when items change or dropdown opens
 *
 * Usage:
 *   const { selectedIndex, setSelectedIndex, listRef, handleKeyDown } =
 *     useDropdownKeyboard({ items, onSelect, onDismiss, isOpen });
 *
 *   // Wire into RichInput:
 *   <RichInput onDropdownKeyDown={handleKeyDown} ... />
 *
 *   // Wire into dropdown list container:
 *   <div ref={listRef}>
 *     {items.map((item, i) => (
 *       <div
 *         data-highlighted={i === selectedIndex ? 'true' : undefined}
 *         onMouseEnter={() => setSelectedIndex(i)}
 *         onClick={() => onSelect(item)}
 *       />
 *     ))}
 *   </div>
 */
export function useDropdownKeyboard<T>({
  items,
  onSelect,
  onDismiss,
  isOpen,
  loading = false,
  onEmptyConfirm,
  resetKey,
}: UseDropdownKeyboardOptions<T>) {
  const [selectedIndex, setSelectedIndex] = useState(0);
  const listRef = useRef<HTMLDivElement>(null);

  // Reset selection to the top when the dropdown (re)opens or — when a resetKey
  // (typically the trigger query) is supplied — when that query changes. Keying
  // the reset on the query instead of the items array means an async result
  // refresh for the SAME query no longer re-zeroes the highlight and throws away
  // the user's arrow-key movement (Bug 1 Defect 4).
  useEffect(() => {
    setSelectedIndex(0);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [resetKey, isOpen]);

  // Keep the index in range as the list grows/shrinks so the highlight never
  // dangles past the end (also preserves the legacy "reset on shrink" behavior
  // for callers that don't pass a resetKey).
  useEffect(() => {
    setSelectedIndex(prev => (prev >= items.length ? 0 : prev));
  }, [items.length]);

  // Auto-scroll selected item into view whenever selectedIndex changes.
  // Uses getBoundingClientRect (viewport coords) instead of scrollIntoView because
  // the list container is position:static — items' offsetParent skips past it to the
  // outer absolute wrapper, causing scrollIntoView to miscalculate scroll deltas.
  useEffect(() => {
    if (!listRef.current) return;
    const list = listRef.current;
    const selected = list.querySelector<HTMLElement>('[data-highlighted="true"]');
    if (!selected) return;
    const listRect = list.getBoundingClientRect();
    const itemRect = selected.getBoundingClientRect();
    if (itemRect.top < listRect.top) {
      list.scrollTop -= listRect.top - itemRect.top;
    } else if (itemRect.bottom > listRect.bottom) {
      list.scrollTop += itemRect.bottom - listRect.bottom;
    }
  }, [selectedIndex]);

  const handleKeyDown = useCallback(
    (e: React.KeyboardEvent | KeyboardEvent): boolean => {
      if (!isOpen) return false;

      switch (e.key) {
        case 'ArrowDown':
          if (items.length === 0) return false;
          e.preventDefault();
          e.stopPropagation();
          setSelectedIndex(prev => (prev + 1) % items.length);
          return true;

        case 'ArrowUp':
          if (items.length === 0) return false;
          e.preventDefault();
          e.stopPropagation();
          setSelectedIndex(prev => (prev - 1 + items.length) % items.length);
          return true;

        case 'Enter':
        case 'Tab':
          // Dropdown is open but the list is momentarily empty. Three ordered cases,
          // none of which must let the keystroke fall through and submit the message
          // WHILE a trigger is active (Bug 1 Defect 3):
          if (items.length === 0) {
            // 1) The parent can eagerly confirm a locally well-formed entry that
            //    doesn't need the async list (e.g. chip a typed `#KEY-123`). This
            //    fires whether or not results are still loading.
            if (onEmptyConfirm?.()) {
              e.preventDefault();
              e.stopPropagation();
              return true;
            }
            // 2) Results are still in-flight — swallow the key so it neither submits
            //    nor dismisses; the user can press Enter again once results land.
            if (loading) {
              e.preventDefault();
              e.stopPropagation();
              return true;
            }
            // 3) Settled with genuinely zero results — dismiss and return false so the
            //    event can bubble up to the form's submit handler (legacy behavior).
            onDismiss();
            return false;
          }
          e.preventDefault();
          e.stopPropagation();
          if (items[selectedIndex] !== undefined) {
            onSelect(items[selectedIndex]!);
          } else {
            onDismiss();
          }
          return true;

        case 'Escape':
          e.preventDefault();
          e.stopPropagation();
          onDismiss();
          return true;

        default:
          return false;
      }
    },
    [isOpen, items, selectedIndex, onSelect, onDismiss, loading, onEmptyConfirm]
  );

  return { selectedIndex, setSelectedIndex, listRef, handleKeyDown };
}
