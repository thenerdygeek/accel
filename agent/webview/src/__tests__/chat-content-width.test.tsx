/**
 * §19-A — chat content max-width for readability.
 *
 * On wide/ultrawide windows chat paragraphs + code ran edge-to-edge (~1500px),
 * producing very long lines. Both the finalized message rows (ItemContainer) and
 * the trailing streaming content (ChatFooter) must share ONE centered, bounded
 * reading column. App-level chrome (top bar, stats bar, input) renders outside
 * MessageList and stays full-width — not asserted here, guaranteed structurally.
 */
import { describe, it, expect, vi, afterEach } from 'vitest';
import { render, cleanup } from '@testing-library/react';
import { CHAT_CONTENT_COLUMN, ItemContainer } from '@/components/chat/MessageList';

// ApprovalView statically pulls Shiki/DiffHtml (flaky in jsdom) and is irrelevant
// to the width contract — stub it so importing ChatFooter stays cheap.
vi.mock('@/components/agent/ApprovalView', () => ({
  ApprovalView: () => <div data-testid="approval-stub" />,
}));

import { ChatFooter } from '@/components/chat/ChatFooter';

describe('§19-A chat content max-width', () => {
  afterEach(cleanup);

  it('CHAT_CONTENT_COLUMN caps the reading measure and centers it', () => {
    expect(CHAT_CONTENT_COLUMN).toMatch(/max-w-/);
    expect(CHAT_CONTENT_COLUMN).toMatch(/mx-auto/);
  });

  it('each message row is bounded to the reading column and keeps its gutter', () => {
    const { container } = render(
      <ItemContainer data-index={0} data-item-index={0} data-known-size={0} item={undefined}>
        hello
      </ItemContainer>,
    );
    const row = container.firstElementChild as HTMLElement;
    expect(row.className).toContain('max-w-');
    // Gutter preserved so content never hugs the edges on narrow widths.
    expect(row.className).toContain('px-4');
  });

  it('the streaming footer shares the same bounded column', () => {
    const { container } = render(<ChatFooter />);
    const root = container.firstElementChild as HTMLElement;
    expect(root.className).toContain('max-w-');
  });
});
