/**
 * S3 — `<UsageIndicator>` must be mounted in the LIVE chat tree.
 *
 * `usage-indicator-phase7.test.tsx` already pins the component in isolation
 * (format, color thresholds, bridge-missing fallback). What that suite can't
 * see is whether anything in the real `App.tsx → InputBar` tree actually
 * RENDERS it — the component was previously mounted only in the Playwright dev
 * harness (`harness/HarnessApp.tsx`), so the live token bar stayed dark.
 *
 * This file renders `<InputBar />` (the component that owns the input box and
 * is scoped to chat view) and asserts the indicator is present in its output.
 * Pre-mount this is RED (zero indicators in the InputBar subtree); after the
 * mount it is GREEN.
 *
 * Mocking strategy mirrors `input-bar-next-step-hint.integration.test.tsx`:
 *   - `@/bridge/jcef-bridge` (+ the relative alias) is hoisted-mocked so
 *     InputBar's transitive bridge imports resolve.
 *   - `react-virtuoso` is shimmed — InputBar is the SUT, not MessageList.
 */
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, act } from '@testing-library/react';
import { useChatStore } from '@/stores/chatStore';

vi.mock('@/bridge/jcef-bridge', () => ({
  kotlinBridge: {
    sendMessage: vi.fn(),
    sendMessageWithMentions: vi.fn(),
    cancelTask: vi.fn(),
    newChat: vi.fn(),
    openSettings: vi.fn(),
  },
  isJcefEnvironment: () => false,
  preloadDiff2Html: () => Promise.resolve(),
  initBridge: () => {},
}));

vi.mock('../bridge/jcef-bridge', () => ({
  kotlinBridge: {
    sendMessage: vi.fn(),
    sendMessageWithMentions: vi.fn(),
    cancelTask: vi.fn(),
    newChat: vi.fn(),
    openSettings: vi.fn(),
  },
  isJcefEnvironment: () => false,
  preloadDiff2Html: () => Promise.resolve(),
  initBridge: () => {},
}));

vi.mock('react-virtuoso', () => ({
  Virtuoso: ({ totalCount, itemContent }: { totalCount: number; itemContent: (i: number) => React.ReactNode }) => (
    <div role="log">
      {Array.from({ length: totalCount }, (_, i) => (
        <div key={i}>{itemContent(i)}</div>
      ))}
    </div>
  ),
}));

import { InputBar } from '@/components/input/InputBar';

describe('InputBar — UsageIndicator mount (S3)', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    useChatStore.getState().clearChat();
  });

  afterEach(() => {
    delete (window as any).workflowAgent;
    useChatStore.getState().clearChat();
  });

  it('mounts exactly one UsageIndicator inside the live InputBar tree', () => {
    // Bridge absent → the indicator still renders its 0/132K fallback.
    delete (window as any).workflowAgent;
    render(<InputBar />);
    // getAllByTestId throws on zero; queryAllByTestId lets us pin "exactly one"
    // (guards both the pre-mount RED and an accidental double-mount).
    expect(screen.queryAllByTestId('usage-indicator')).toHaveLength(1);
  });

  it('reflects live context usage supplied by the Kotlin bridge', async () => {
    (window as any).workflowAgent = {
      getContextUsage: vi.fn().mockResolvedValue({ used: 23_000, max: 132_000 }),
    };
    render(<InputBar />);
    // Let the indicator's on-mount fetch resolve.
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    const strip = screen.getByTestId('usage-indicator');
    expect(strip).toHaveTextContent(/23K\s*\/\s*132K\s*used.*17%/i);
  });
});
