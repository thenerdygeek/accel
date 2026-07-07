import { memo } from 'react';
import { useChatStore } from '@/stores/chatStore';

export const SessionStatsChips = memo(function SessionStatsChips() {
  const stats = useChatStore(s => s.sessionStats);
  if (!stats) return null;

  const showCost = stats.estimatedCostUsd !== null && stats.estimatedCostUsd >= 0.005;
  const formatCost = (c: number) => c >= 0.01 ? `≈ $${c.toFixed(2)}` : `≈ $${c.toFixed(3)}`;
  const formatTokens = (n: number) => {
    if (n >= 1_000_000) return `${(n / 1_000_000).toFixed(1)}M`;
    if (n >= 1_000) return `${(n / 1_000).toFixed(1)}K`;
    return `${n}`;
  };
  const formatDuration = (ms: number) => {
    const s = Math.round(ms / 1000);
    if (s < 60) return `${s}s`;
    const m = Math.floor(s / 60);
    return `${m}m ${s % 60}s`;
  };

  return (
    <div className="flex items-center gap-1.5">
      {(stats.tokensIn > 0 || stats.tokensOut > 0) && (
        <span
          className="text-[10px] tabular-nums"
          style={{ color: 'var(--fg-muted, #6b7280)' }}
          title={`Tokens: ${stats.tokensIn.toLocaleString()} in / ${stats.tokensOut.toLocaleString()} out (cumulative this session)`}
        >
          ↕ {formatTokens(stats.tokensIn)}/{formatTokens(stats.tokensOut)}
        </span>
      )}

      {showCost && (
        <span
          className="text-[10px] font-medium tabular-nums"
          style={{ color: 'var(--fg-muted, #6b7280)' }}
          title="Est. cost at public list pricing."
        >
          {formatCost(stats.estimatedCostUsd!)}
        </span>
      )}

      {typeof stats.iterations === 'number' && stats.iterations > 0 && (
        <span
          data-testid="stats-iterations"
          className="text-[10px] tabular-nums"
          style={{ color: 'var(--fg-muted, #6b7280)' }}
          title={`${stats.iterations} iterations this session`}
        >
          ⟳ {stats.iterations}
        </span>
      )}

      {typeof stats.durationMs === 'number' && stats.durationMs > 0 && (
        <span
          data-testid="stats-duration"
          className="text-[10px] tabular-nums"
          style={{ color: 'var(--fg-muted, #6b7280)' }}
          title="Elapsed time this session"
        >
          ⏱ {formatDuration(stats.durationMs)}
        </span>
      )}
    </div>
  );
});
