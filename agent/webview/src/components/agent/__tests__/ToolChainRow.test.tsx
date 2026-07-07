// Copyright 2025-2026 Workflow Orchestrator Contributors
// SPDX-License-Identifier: Apache-2.0
//
// Bug 2a — long tool chains lagged because ChatView collapsed consecutive
// `say:'TOOL'` messages into ONE always-mounted <ToolCallChain> mega-row that
// defeated Virtuoso. The fix emits one <ToolChainRow> per tool so each becomes
// its own virtualized row. These tests pin that a ToolChainRow renders a SINGLE
// tool while preserving the chain's visual + a11y grouping, and that two of
// them are independent rows (no shared mega-row).
import { describe, it, expect, afterEach, vi } from 'vitest'
import { render, screen, cleanup } from '@testing-library/react'
import { ToolChainRow } from '../ToolCallChain'

// Heavy deps that only matter when a tool row is expanded.
vi.mock('@/hooks/useShiki', () => ({
  useShiki: () => ({ html: null, isLoading: false }),
}))
vi.mock('@/components/rich/DiffHtml', () => ({
  DiffHtml: () => <div data-testid="diff-html-mock" />,
  preloadDiff2Html: () => {},
}))

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
})

function tc(over: Partial<{ id: string; name: string; status: string; args: string; result: string }> = {}) {
  return {
    id: 'call-1',
    name: 'read_file',
    status: 'COMPLETED' as const,
    args: '{"file_path":"x.kt"}',
    result: '',
    ...over,
  } as any
}

describe('ToolChainRow (per-tool virtualized row — bug 2a)', () => {
  it('renders a SINGLE tool as its own chain-of-thought row (grouping preserved)', () => {
    render(<ToolChainRow toolCall={tc()} />)
    // The reused <ChainOfThought> wrapper keeps role="list" + the accessible
    // "Chain of thought" name, so a chain split across rows still reads as a set.
    expect(screen.getByRole('list', { name: /chain of thought/i })).toBeTruthy()
    // Exactly one tool row (listitem) — this is not the collapsed mega-row.
    expect(screen.getAllByRole('listitem')).toHaveLength(1)
    expect(screen.getByText('read_file')).toBeTruthy()
  })

  it('two ToolChainRows are two independent rows (no single always-mounted mega-row)', () => {
    render(
      <div>
        <ToolChainRow toolCall={tc({ id: 'a', name: 'read_file' })} />
        <ToolChainRow toolCall={tc({ id: 'b', name: 'search_code' })} />
      </div>,
    )
    // Each tool is its own list/row so Virtuoso can virtualize + measure them
    // separately — the whole point of the 2a split.
    expect(screen.getAllByRole('list', { name: /chain of thought/i })).toHaveLength(2)
    expect(screen.getAllByRole('listitem')).toHaveLength(2)
    expect(screen.getByText('read_file')).toBeTruthy()
    expect(screen.getByText('search_code')).toBeTruthy()
  })
})
