import { useEffect, useState } from 'react';
import { Undo2, X } from 'lucide-react';
import { useChatStore } from '@/stores/chatStore';

/**
 * Discoverability surface for §7 item 4. When a run ends CANCELLED and left file
 * changes behind, offer a one-click revert wired to the existing `_revertAll`
 * bridge (same target as EditStatsBar's ⟲ Revert all). Quiet otherwise.
 */
export function CancelRevertOffer() {
  const status = useChatStore(s => s.session.status);
  const aggregateDiff = useChatStore(s => s.aggregateDiff);
  const [dismissed, setDismissed] = useState(false);

  // Re-arm the offer whenever the run leaves the CANCELLED state (a new turn).
  useEffect(() => {
    if (status !== 'CANCELLED') setDismissed(false);
  }, [status]);

  const hasChanges = !!aggregateDiff &&
    (aggregateDiff.totalAdded > 0 || aggregateDiff.totalRemoved > 0 || aggregateDiff.files.length > 0);
  if (status !== 'CANCELLED' || !hasChanges || dismissed) return null;

  const fileCount = aggregateDiff!.files.length;
  return (
    <div
      className="mx-3 my-2 flex items-center gap-3 rounded-lg px-4 py-3 animate-[fade-in_200ms_ease-out]"
      style={{ backgroundColor: 'var(--hover-overlay, rgba(255,255,255,0.03))', border: '1px solid var(--border)' }}
    >
      <span className="text-[12px] flex-1" style={{ color: 'var(--fg-muted)' }}>
        Run cancelled — {fileCount} file{fileCount === 1 ? '' : 's'} changed. Revert changes from this run?
      </span>
      <button
        className="flex items-center gap-1.5 rounded-md px-3 py-1.5 text-[12px] font-medium transition-colors"
        style={{ color: 'var(--accent, #6366f1)', backgroundColor: 'var(--hover-overlay, rgba(255,255,255,0.03))', border: '1px solid var(--border)' }}
        onClick={() => { (window as any)._revertAll?.(); setDismissed(true); }}
      >
        <Undo2 size={12} /> Revert all
      </button>
      <button
        className="p-1 rounded hover:opacity-80 transition-opacity"
        style={{ color: 'var(--fg-muted)' }}
        onClick={() => setDismissed(true)}
        aria-label="Dismiss"
        title="Dismiss"
      >
        <X size={13} />
      </button>
    </div>
  );
}
