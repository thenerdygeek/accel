// Copyright 2025-2026 Workflow Orchestrator Contributors
// SPDX-License-Identifier: Apache-2.0
//
// Bug 2a/2c — MessageList exposes a per-row `itemClassName` so ChatView can
// tighten the gap between consecutive per-tool rows that belong to one chain
// (so a split chain still reads as a grouped set) WITHOUT using a margin
// (Virtuoso's height measurement ignores margins → scrollbar drift). The class
// is applied as PADDING inside the measured item container. These tests drive
// the real `components.Item` (ItemContainer) with Virtuoso's `context` so the
// spacing plumbing is exercised end to end.
import { describe, it, expect } from 'vitest'
import { render } from '@testing-library/react'
import { vi } from 'vitest'

// Minimal Virtuoso shim that renders through `components.Item` (the real
// ItemContainer) and forwards `context` exactly as Virtuoso does, so we can
// assert the resolved per-row class on the item wrapper.
vi.mock('react-virtuoso', () => ({
  Virtuoso: ({ totalCount, itemContent, computeItemKey, components, context }: any) => {
    const Item = components?.Item ?? (({ children, ...p }: any) => <div {...p}>{children}</div>)
    return (
      <div role="log">
        {Array.from({ length: totalCount }, (_, i) => (
          <Item
            key={computeItemKey ? computeItemKey(i) : i}
            data-index={i}
            data-item-index={i}
            data-known-size={0}
            context={context}
          >
            {itemContent(i)}
          </Item>
        ))}
      </div>
    )
  },
}))

import { MessageList } from '@/components/chat/MessageList'

describe('MessageList per-row spacing (itemClassName)', () => {
  it('applies the caller class to a row and pb-3 to the rest', () => {
    const { container } = render(
      <MessageList
        count={3}
        renderItem={(i) => <div data-testid={`row-${i}`}>row {i}</div>}
        itemClassName={(i) => (i === 0 ? 'pb-1' : undefined)}
      />,
    )
    const items = container.querySelectorAll('[data-item-index]')
    expect(items).toHaveLength(3)
    // Row 0 tightened (grouped tool continuation); no default pb-3 leaks in.
    expect(items[0]!.className).toContain('pb-1')
    expect(items[0]!.className).not.toContain('pb-3')
    // Rows 1 & 2 fall back to the default 12px gap.
    expect(items[1]!.className).toContain('pb-3')
    expect(items[2]!.className).toContain('pb-3')
    // Horizontal gutter is always present.
    for (const el of items) expect(el.className).toContain('px-4')
  })

  it('defaults every row to pb-3 when no itemClassName is supplied', () => {
    const { container } = render(
      <MessageList count={2} renderItem={(i) => <div>row {i}</div>} />,
    )
    const items = container.querySelectorAll('[data-item-index]')
    expect(items).toHaveLength(2)
    for (const el of items) {
      expect(el.className).toContain('pb-3')
      expect(el.className).not.toContain('pb-1')
    }
  })
})
