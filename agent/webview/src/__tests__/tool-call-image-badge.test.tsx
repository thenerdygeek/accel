import { describe, expect, it } from 'vitest';
import { render, screen } from '@testing-library/react';
import { ToolCallChain } from '@/components/agent/ToolCallChain';

describe('ToolCallChain image badge (S1)', () => {
  it('renders "N images" when the tool result carries imageRefs', () => {
    const toolCalls = [{
      id: 'x', name: 'download_attachment', args: '{}', status: 'COMPLETED' as const,
      imageRefs: [{ sha256: 'a' }, { sha256: 'b' }],
    }];
    render(<ToolCallChain toolCalls={toolCalls as any} />);
    expect(screen.getByTestId('tool-image-badge')).toHaveTextContent('2 images');
  });

  it('renders singular "1 image" for a single ref', () => {
    const toolCalls = [{
      id: 'x', name: 'download_attachment', args: '{}', status: 'COMPLETED' as const,
      imageRefs: [{ sha256: 'a' }],
    }];
    render(<ToolCallChain toolCalls={toolCalls as any} />);
    expect(screen.getByTestId('tool-image-badge')).toHaveTextContent('1 image');
  });

  it('renders no badge when imageRefs is absent', () => {
    const toolCalls = [{ id: 'x', name: 'read_file', args: '{}', status: 'COMPLETED' as const }];
    render(<ToolCallChain toolCalls={toolCalls as any} />);
    expect(screen.queryByTestId('tool-image-badge')).not.toBeInTheDocument();
  });
});
