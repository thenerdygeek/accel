import { describe, expect, it } from 'vitest';
import { render, screen } from '@testing-library/react';
import { useChatStore } from '@/stores/chatStore';
import { SessionStatsChips } from '@/components/chat/SessionStatsChips';

describe('SessionStatsChips iterations/duration (S5)', () => {
  it('renders iterations and duration when present', () => {
    useChatStore.setState({ sessionStats: { modelId: null, tokensIn: 1000, tokensOut: 500, estimatedCostUsd: null, iterations: 7, durationMs: 65_000 } });
    render(<SessionStatsChips />);
    expect(screen.getByText(/7/)).toBeInTheDocument();       // iterations
    expect(screen.getByText(/1m 5s/)).toBeInTheDocument();   // 65s duration
  });

  it('omits the iteration/duration chips when absent (graceful)', () => {
    useChatStore.setState({ sessionStats: { modelId: null, tokensIn: 1000, tokensOut: 500, estimatedCostUsd: null } });
    render(<SessionStatsChips />);
    expect(screen.queryByTestId('stats-iterations')).not.toBeInTheDocument();
    expect(screen.queryByTestId('stats-duration')).not.toBeInTheDocument();
  });
});
