/**
 * Terminal — command vs output copy affordances (§18).
 *
 * A user clicking "copy" on a command expects the BARE runnable command, not the
 * output block and not a `run_command(...)`-wrapped string. This pins that the
 * Terminal header exposes a "Copy command" button copying the bare command, kept
 * separate from the "Copy output" button copying stdout/stderr.
 */
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, fireEvent, cleanup } from '@testing-library/react';
import { Terminal } from '@/components/ui/tool-ui/terminal';

/** Simulate JCEF environment so CopyButton routes through the bridge. */
function mockJcefEnvironment() {
  Object.defineProperty(window, 'location', {
    value: { ...window.location, origin: 'http://workflow-agent' },
    writable: true,
    configurable: true,
  });
}

function mockBrowserEnvironment() {
  Object.defineProperty(window, 'location', {
    value: { ...window.location, origin: 'http://localhost' },
    writable: true,
    configurable: true,
  });
}

describe('Terminal — command/output copy affordances', () => {
  const BARE_COMMAND = 'echo hi && ls -la';
  const OUTPUT = 'file1\nfile2';

  beforeEach(() => {
    cleanup();
    mockJcefEnvironment();
    (window as any)._copyToClipboard = vi.fn();
  });

  afterEach(() => {
    mockBrowserEnvironment();
  });

  it('exposes a command-copy button that copies the BARE command (no wrapping, no output)', () => {
    render(<Terminal command={BARE_COMMAND} stdout={OUTPUT} exitCode={0} />);

    const copyCmd = screen.getByTitle('Copy command');
    fireEvent.click(copyCmd);

    // Exactly the bare command — not `run_command(...)`-wrapped, not the output.
    expect((window as any)._copyToClipboard).toHaveBeenCalledWith(BARE_COMMAND);
    expect((window as any)._copyToClipboard).not.toHaveBeenCalledWith(OUTPUT);
  });

  it('keeps the output-copy button separate and copies stdout/stderr', () => {
    render(<Terminal command={BARE_COMMAND} stdout={OUTPUT} exitCode={0} />);

    const copyOut = screen.getByTitle('Copy output');
    fireEvent.click(copyOut);

    expect((window as any)._copyToClipboard).toHaveBeenCalledWith(OUTPUT);
    expect((window as any)._copyToClipboard).not.toHaveBeenCalledWith(BARE_COMMAND);
  });

  it('offers both affordances simultaneously', () => {
    render(<Terminal command={BARE_COMMAND} stdout={OUTPUT} exitCode={0} />);
    expect(screen.getByTitle('Copy command')).toBeDefined();
    expect(screen.getByTitle('Copy output')).toBeDefined();
  });
});
