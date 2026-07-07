import { memo, useEffect, useMemo } from 'react';
import type { MentionSearchResult } from '@/bridge/types';
import { useChatStore } from '@/stores/chatStore';
import { useDropdownKeyboard } from '@/hooks/useDropdownKeyboard';
import { File, Folder, Hash } from 'lucide-react';

const typeIconComponents: Record<string, React.ElementType> = {
  file: File,
  folder: Folder,
  symbol: Hash,
};

const typeIconColors: Record<string, string> = {
  file: 'var(--accent-read, #3b82f6)',
  folder: 'var(--accent-read, #3b82f6)',
  symbol: 'var(--accent-search, #a78bfa)',
};

const typeLabels: Record<string, string> = {
  file: 'Files',
  folder: 'Folders',
  symbol: 'Symbols',
};

/**
 * Score a result against a query for relevance ranking.
 * Higher score = more relevant. Name matches always beat path-only matches.
 * Returns 0 for non-matches; callers must drop zeros when query is non-empty
 * so stale results from a prior query don't bleed through during the bridge debounce.
 */
export function relevanceScore(label: string | undefined, path: string | undefined, query: string): number {
  if (!query || !label) return 0;
  const q = query.toLowerCase();
  const l = label.toLowerCase();
  const nameNoExt = l.replace(/\.[^.]+$/, '').replace(/\/$/, '');
  const p = (path ?? '').toLowerCase();

  if (nameNoExt.startsWith(q)) return 100;

  const fileName = l.includes('/') ? l.split('/').pop()! : l;
  if (fileName.replace(/\.[^.]+$/, '').startsWith(q)) return 95;

  const escaped = q.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  if (new RegExp(`(?:^|[_\\-A-Z])${escaped}`, 'i').test(nameNoExt)) return 85;

  if (l.includes(q)) return 75;

  if (p.includes(q)) return 30;

  return 0;
}

/**
 * Build the flat, ordered mention list shown in the dropdown AND used for keyboard
 * navigation. Single source of truth so the highlighted index (InputBar's keyboard
 * hook) and the visible rows (this component) compute from identical logic and
 * can't diverge — Bug 1 Defect 4. Applies:
 *   - Staleness gate: drop everything when Kotlin's echoed results query doesn't
 *     match the current query (i.e. results are still in-flight for the new query).
 *   - Relevance gate: for non-empty queries, drop score=0 items so a late in-flight
 *     response can't surface unrelated items. Empty queries (open-tabs mode) keep
 *     score=0 items — that's their natural state.
 *   - Per-group cap + stable file → folder → symbol order.
 * Exported for unit testing and for InputBar's parallel keyboard list.
 */
export function buildMentionFlatItems(
  mentionResults: MentionSearchResult[],
  mentionResultsQuery: string,
  query: string,
): MentionSearchResult[] {
  if (mentionResultsQuery !== query) return [];
  const maxPerGroup = query ? 5 : 8;
  const scored = mentionResults
    .filter(r => r.type === 'file' || r.type === 'folder' || r.type === 'symbol')
    .map(r => ({ ...r, score: relevanceScore(r.label, r.path, query) }))
    .filter(r => !query || r.score > 0);

  const grouped: Record<string, typeof scored> = {};
  for (const r of scored) {
    (grouped[r.type] ??= []).push(r);
  }
  for (const type in grouped) {
    grouped[type] = grouped[type]!
      .sort((a, b) => b.score - a.score)
      .slice(0, maxPerGroup);
  }

  return (['file', 'folder', 'symbol'] as const).flatMap(t => grouped[t] ?? []);
}

interface MentionDropdownProps {
  query: string;
  onSelect: (result: MentionSearchResult) => void;
  onDismiss: () => void;
  selectedIndex: number;
  setSelectedIndex: (i: number) => void;
  listRef: React.RefObject<HTMLDivElement>;
  /** Optional in-flight override from InputBar. Covers the first-open window (before
   *  any bridge reply lands) that the internal resultsQuery!==query check can't see —
   *  keeps the "Searching…" state and the empty-list Enter guard in sync (Bug 1 Fix 3). */
  loading?: boolean;
}

export const MentionDropdown = memo(function MentionDropdown({
  query,
  onSelect,
  onDismiss: _onDismiss,
  selectedIndex,
  setSelectedIndex,
  listRef,
  loading: loadingProp,
}: MentionDropdownProps) {
  const mentionResults = useChatStore(s => s.mentionResults);
  const mentionResultsQuery = useChatStore(s => s.mentionResultsQuery);
  const setPendingMentionQuery = useChatStore(s => s.setPendingMentionQuery);

  // Request search results from Kotlin
  // Always request `all:` — for empty query, Kotlin returns open editor tabs (active file first)
  useEffect(() => {
    const timer = setTimeout(() => {
      // Record the query we're requesting so the store drops late, out-of-order
      // responses for older queries instead of clobbering current results.
      setPendingMentionQuery(query);
      window._searchMentions?.(`all:${query}`);
    }, 200);
    return () => clearTimeout(timer);
  }, [query, setPendingMentionQuery]);

  // Flat ordered list — shared logic with InputBar's keyboard list so the two
  // never diverge (see buildMentionFlatItems).
  const flatItems = useMemo(
    () => buildMentionFlatItems(mentionResults, mentionResultsQuery, query),
    [mentionResults, mentionResultsQuery, query],
  );

  // Results for the current query are still in-flight while Kotlin's echoed
  // results query lags the current query (200ms debounce + bridge round-trip).
  // Show a "Searching…" state instead of "No results found." during that window
  // so the popup stays open with a clear loading affordance (Bug 1 Defect 2). When
  // InputBar supplies a `loading` prop it wins — it additionally covers the first-open
  // window before any reply lands, which the resultsQuery!==query check can't see.
  const loading = loadingProp !== undefined ? loadingProp : (mentionResultsQuery !== query);

  // Group boundaries for rendering headings
  const groups = useMemo(() => {
    const result: { type: string; items: typeof flatItems; startIndex: number }[] = [];
    let cursor = 0;
    for (const type of ['file', 'folder', 'symbol'] as const) {
      const items = flatItems.filter(r => r.type === type);
      if (items.length > 0) {
        result.push({ type, items, startIndex: cursor });
        cursor += items.length;
      }
    }
    return result;
  }, [flatItems]);

  const isEmpty = flatItems.length === 0;

  return (
    <div className="absolute bottom-full left-0 mb-1 min-w-[420px] max-w-[560px] w-max z-50">
      {/* onMouseDown preventDefault keeps focus in the contenteditable input
          so insertChip can find the trigger text when onClick fires */}
      <div
        onMouseDown={(e) => e.preventDefault()}
        className="rounded-lg overflow-hidden"
        style={{
          backgroundColor: 'var(--surface-elevated, var(--toolbar-bg, var(--popover)))',
          border: '1px solid var(--border)',
          boxShadow: '0 8px 30px rgba(0, 0, 0, 0.5), 0 2px 8px rgba(0, 0, 0, 0.3)',
        }}
      >
        {isEmpty ? (
          <div
            className="text-xs py-4 text-center"
            style={{ color: 'var(--fg-muted)' }}
          >
            {loading ? 'Searching…' : 'No results found.'}
          </div>
        ) : (
          <div
            ref={listRef}
            className="max-h-64 overflow-y-auto p-1 dropdown-scroll"
          >
            {/* Empty query: label the section as open tabs */}
            {!query && groups.some(g => g.type === 'file') && (
              <div
                className="px-2 py-1 text-[10px] font-medium uppercase tracking-wider"
                style={{ color: 'var(--fg-muted)' }}
              >
                Open Tabs
              </div>
            )}
            {groups.map(({ type, items, startIndex }) => (
              <div key={type}>
                {/* Group heading (only when searching — open tabs header shown above) */}
                {query && (
                  <div
                    className="px-2 py-1 text-[10px] font-medium uppercase tracking-wider"
                    style={{ color: 'var(--fg-muted)' }}
                  >
                    {typeLabels[type] ?? type}
                  </div>
                )}
                {items.map((r, localIdx) => {
                  const globalIdx = startIndex + localIdx;
                  const highlighted = globalIdx === selectedIndex;
                  const IconComponent = typeIconComponents[r.type] ?? File;
                  const iconColor = typeIconColors[r.type] ?? 'var(--fg-muted)';

                  return (
                    <div
                      key={r.path ?? r.label}
                      data-highlighted={highlighted ? 'true' : undefined}
                      onClick={() => onSelect(r)}
                      onMouseEnter={() => setSelectedIndex(globalIdx)}
                      className="dropdown-item flex items-center gap-2 px-2 py-1.5 rounded text-xs cursor-default"
                      style={{
                        backgroundColor: highlighted
                          ? 'var(--hover-overlay, rgba(255,255,255,0.08))'
                          : 'transparent',
                        borderLeft: highlighted
                          ? '2px solid var(--accent, #6366f1)'
                          : '2px solid transparent',
                        transition: 'background-color 0.1s ease, border-color 0.1s ease',
                        fontWeight: highlighted ? 500 : 400,
                      }}
                    >
                      <IconComponent
                        className="size-3.5 shrink-0"
                        style={{ color: iconColor }}
                      />
                      <span className="truncate">{r.label}</span>
                      {r.description && (
                        <span
                          className="ml-auto text-[10px] truncate max-w-[280px]"
                          style={{ color: 'var(--fg-muted)' }}
                        >
                          {r.description}
                        </span>
                      )}
                    </div>
                  );
                })}
              </div>
            ))}

            {/* Empty query hint: show searchable types */}
            {!query && (
              <div
                className="flex items-center gap-3 px-2 py-1.5 mt-0.5 border-t text-[10px]"
                style={{ color: 'var(--fg-muted)', borderColor: 'color-mix(in srgb, var(--border) 50%, transparent)' }}
              >
                <span>Type to search</span>
                <span className="flex items-center gap-1"><File className="size-2.5" style={{ color: typeIconColors.file }} /> files</span>
                <span className="flex items-center gap-1"><Folder className="size-2.5" style={{ color: typeIconColors.folder }} /> folders</span>
                <span className="flex items-center gap-1"><Hash className="size-2.5" style={{ color: typeIconColors.symbol }} /> symbols</span>
              </div>
            )}
          </div>
        )}
      </div>
    </div>
  );
});

// ── Re-export the hook wiring helper so InputBar can call it ──

export { useDropdownKeyboard };
export type { MentionDropdownProps };
