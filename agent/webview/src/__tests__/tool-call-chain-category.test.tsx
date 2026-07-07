import { describe, expect, it } from 'vitest';
import { render, screen } from '@testing-library/react';
import { ToolCallChain } from '@/components/agent/ToolCallChain';

function tc(name: string) {
  return [{ id: 'x', name, args: '{"file_path":"src/A.kt"}', status: 'COMPLETED' as const }];
}

describe('ToolCallChain category mapping (S2)', () => {
  it('create_file renders a WRITE badge, not the generic TOOL badge', () => {
    render(<ToolCallChain toolCalls={tc('create_file') as any} />);
    expect(screen.getByText('WRITE')).toBeInTheDocument();
    expect(screen.queryByText('TOOL')).not.toBeInTheDocument();
  });

  it('delete_file renders a WRITE badge, not the generic TOOL badge', () => {
    render(<ToolCallChain toolCalls={tc('delete_file') as any} />);
    expect(screen.getByText('WRITE')).toBeInTheDocument();
    expect(screen.queryByText('TOOL')).not.toBeInTheDocument();
  });
});
