import { describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import { SessionCard } from '@/components/history/SessionCard';
import type { HistoryItem } from '@/bridge/types';

function base(over: Partial<HistoryItem>): HistoryItem {
  return { id: 's', ts: Date.now(), task: 'T', tokensIn: 0, tokensOut: 0, totalCost: 0, isFavorited: false, ...over } as HistoryItem;
}
const noop = { onResume: vi.fn(), onDelete: vi.fn(), onToggleFavorite: vi.fn() };

describe('SessionCard run-status badge (S7)', () => {
  it('shows a CANCELLED badge when status is CANCELLED', () => {
    render(<SessionCard item={base({ status: 'CANCELLED' })} {...noop} />);
    expect(screen.getByText(/cancelled/i)).toBeInTheDocument();
  });
  it('shows no run-status badge when status is absent', () => {
    render(<SessionCard item={base({})} {...noop} />);
    expect(screen.queryByTestId('run-status-badge')).not.toBeInTheDocument();
  });
});
