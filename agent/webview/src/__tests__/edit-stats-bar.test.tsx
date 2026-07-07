import { describe, expect, it, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, act } from '@testing-library/react';
import { EditStatsBar } from '@/components/agent/EditStatsBar';

const sampleDiff = {
  totalAdded: 57, totalRemoved: 11,
  files: [
    { path: 'src/Foo.kt', added: 45, removed: 8, status: 'MODIFIED' as const },
    { path: 'src/Bar.kt', added: 12, removed: 3, status: 'CREATED' as const },
  ],
};

describe('EditStatsBar', () => {
  beforeEach(() => {
    (window as any)._revertFileToBaseline = vi.fn();
    (window as any)._revertAll = vi.fn();
    (window as any)._navigateToFile = vi.fn();
  });

  it('renders nothing when diff is null', () => {
    const { container } = render(<EditStatsBar diff={null} />);
    expect(container.firstChild).toBeNull();
  });

  it('renders totals and file count when collapsed', () => {
    render(<EditStatsBar diff={sampleDiff} />);
    expect(screen.getByText('+57')).toBeInTheDocument();
    expect(screen.getByText('-11')).toBeInTheDocument();
    expect(screen.getByText(/2 files/)).toBeInTheDocument();
  });

  it('shows per-file rows when expanded', () => {
    render(<EditStatsBar diff={sampleDiff} />);
    fireEvent.click(screen.getByLabelText(/expand/i));
    expect(screen.getByText('src/Foo.kt')).toBeInTheDocument();
    expect(screen.getByText('src/Bar.kt')).toBeInTheDocument();
  });

  it('per-file revert calls _revertFileToBaseline with the path', () => {
    render(<EditStatsBar diff={sampleDiff} />);
    fireEvent.click(screen.getByLabelText(/expand/i));
    const fooRow = screen.getByText('src/Foo.kt').closest('[data-testid="file-row"]')!;
    fireEvent.click(fooRow.querySelector('[aria-label="Revert this file"]')!);
    expect((window as any)._revertFileToBaseline).toHaveBeenCalledWith('src/Foo.kt');
  });

  it('clicking the file path opens the file via _navigateToFile', () => {
    render(<EditStatsBar diff={sampleDiff} />);
    fireEvent.click(screen.getByLabelText(/expand/i));
    fireEvent.click(screen.getByText('src/Foo.kt'));
    expect((window as any)._navigateToFile).toHaveBeenCalledWith('src/Foo.kt');
  });

  // "Revert all" must use an inline two-step confirm, not native window.confirm
  // (which does not work in the JCEF webview — see UserMessageRevertButton).
  it('first click on "Revert all" asks for confirmation inline, does not revert', () => {
    const confirmSpy = vi.spyOn(window, 'confirm');
    render(<EditStatsBar diff={sampleDiff} />);
    fireEvent.click(screen.getByRole('button', { name: /^revert all$/i }));
    expect((window as any)._revertAll).not.toHaveBeenCalled();
    expect(confirmSpy).not.toHaveBeenCalled();
    expect(screen.getByRole('button', { name: /confirm revert all/i })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /cancel revert all/i })).toBeInTheDocument();
    confirmSpy.mockRestore();
  });

  it('confirming "Revert all" calls _revertAll', () => {
    render(<EditStatsBar diff={sampleDiff} />);
    fireEvent.click(screen.getByRole('button', { name: /^revert all$/i }));
    fireEvent.click(screen.getByRole('button', { name: /confirm revert all/i }));
    expect((window as any)._revertAll).toHaveBeenCalled();
  });

  it('cancelling "Revert all" does NOT call _revertAll', () => {
    render(<EditStatsBar diff={sampleDiff} />);
    fireEvent.click(screen.getByRole('button', { name: /^revert all$/i }));
    fireEvent.click(screen.getByRole('button', { name: /cancel revert all/i }));
    expect((window as any)._revertAll).not.toHaveBeenCalled();
    expect(screen.getByRole('button', { name: /^revert all$/i })).toBeInTheDocument();
  });

  it('hides MODIFIED files with zero added and zero removed from expanded list', () => {
    const diffWithZeroRow = {
      totalAdded: 12, totalRemoved: 3,
      files: [
        { path: 'src/Foo.kt', added: 12, removed: 3, status: 'MODIFIED' as const },
        { path: 'src/Bar.kt', added: 0, removed: 0, status: 'MODIFIED' as const },
        { path: 'src/Created.kt', added: 0, removed: 0, status: 'CREATED' as const },
      ],
    };
    render(<EditStatsBar diff={diffWithZeroRow} />);
    fireEvent.click(screen.getByLabelText(/expand/i));
    expect(screen.getByText('src/Foo.kt')).toBeInTheDocument();
    expect(screen.queryByText('src/Bar.kt')).not.toBeInTheDocument();
    expect(screen.getByText('src/Created.kt')).toBeInTheDocument();
  });

  // P1 (BACKLOG §15): the two-step confirm must NOT auto-dismiss. A user (or the QA
  // driver) who takes longer than the old 4s timeout to click "Confirm" found the
  // confirm had silently re-rendered the "⟲ Revert all" button in the same spot, so
  // the click RE-ARMED instead of confirming and the revert never fired. Destructive
  // confirms have an explicit Cancel and must never silently time out.
  it('the revert-all confirm does NOT auto-dismiss (persists past 4s; Confirm still fires _revertAll)', () => {
    vi.useFakeTimers();
    try {
      render(<EditStatsBar diff={sampleDiff} />);
      fireEvent.click(screen.getByRole('button', { name: /^revert all$/i }));
      expect(screen.getByRole('button', { name: /confirm revert all/i })).toBeInTheDocument();

      // Advance well past the removed 4s auto-dismiss window.
      act(() => { vi.advanceTimersByTime(10000); });

      // The inline confirm must still be armed — not silently reverted to "⟲ Revert all".
      const confirmBtn = screen.getByRole('button', { name: /confirm revert all/i });
      expect(confirmBtn).toBeInTheDocument();
      expect(screen.queryByRole('button', { name: /^revert all$/i })).not.toBeInTheDocument();

      // A late click on Confirm still performs the revert.
      fireEvent.click(confirmBtn);
      expect((window as any)._revertAll).toHaveBeenCalledTimes(1);
    } finally {
      vi.useRealTimers();
    }
  });
});
