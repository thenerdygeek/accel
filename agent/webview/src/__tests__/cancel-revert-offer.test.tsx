import { describe, expect, it, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import { useChatStore } from '@/stores/chatStore';
import { CancelRevertOffer } from '@/components/agent/CancelRevertOffer';

const diffWithChanges = { totalAdded: 5, totalRemoved: 2, files: [{ path: 'a.kt', added: 5, removed: 2, status: 'MODIFIED' as const }] };

describe('CancelRevertOffer (§7 item 4)', () => {
  beforeEach(() => {
    (window as any)._revertAll = vi.fn();
    useChatStore.setState({ session: { status: 'RUNNING', tokensUsed: 0, durationMs: 0, iterations: 0, filesModified: [] }, aggregateDiff: null });
  });

  it('is hidden while the run is not cancelled', () => {
    useChatStore.setState({ session: { ...useChatStore.getState().session, status: 'RUNNING' }, aggregateDiff: diffWithChanges });
    const { container } = render(<CancelRevertOffer />);
    expect(container.firstChild).toBeNull();
  });

  it('is hidden on cancel when there are no changes', () => {
    useChatStore.setState({ session: { ...useChatStore.getState().session, status: 'CANCELLED' }, aggregateDiff: null });
    const { container } = render(<CancelRevertOffer />);
    expect(container.firstChild).toBeNull();
  });

  it('offers revert on cancel with changes and calls _revertAll', () => {
    useChatStore.setState({ session: { ...useChatStore.getState().session, status: 'CANCELLED' }, aggregateDiff: diffWithChanges });
    render(<CancelRevertOffer />);
    expect(screen.getByText(/cancelled/i)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /revert all/i }));
    expect((window as any)._revertAll).toHaveBeenCalled();
  });

  it('Dismiss hides the offer without reverting', () => {
    useChatStore.setState({ session: { ...useChatStore.getState().session, status: 'CANCELLED' }, aggregateDiff: diffWithChanges });
    render(<CancelRevertOffer />);
    fireEvent.click(screen.getByRole('button', { name: /dismiss/i }));
    expect((window as any)._revertAll).not.toHaveBeenCalled();
    expect(screen.queryByText(/cancelled/i)).not.toBeInTheDocument();
  });
});
