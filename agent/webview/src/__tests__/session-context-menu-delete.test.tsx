import { describe, expect, it, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import { SessionContextMenu } from '@/components/history/SessionContextMenu';
import type { HistoryItem } from '@/bridge/types';

const item = { id: 's1', ts: Date.now(), task: 'T', tokensIn: 0, tokensOut: 0, totalCost: 0, isFavorited: false } as HistoryItem;

function renderMenu(onDelete = vi.fn()) {
  render(
    <SessionContextMenu
      x={10} y={10} item={item}
      onResume={vi.fn()} onToggleFavorite={vi.fn()} onExport={vi.fn()}
      onDelete={onDelete} onClose={vi.fn()}
    />,
  );
  return onDelete;
}

describe('SessionContextMenu delete confirm (S9)', () => {
  it('first Delete click does NOT delete — it asks to confirm', () => {
    const onDelete = renderMenu();
    fireEvent.click(screen.getByText('Delete'));
    expect(onDelete).not.toHaveBeenCalled();
    expect(screen.getByText(/confirm/i)).toBeInTheDocument();
  });

  it('confirming deletes', () => {
    const onDelete = renderMenu();
    fireEvent.click(screen.getByText('Delete'));
    fireEvent.click(screen.getByText(/confirm/i));
    expect(onDelete).toHaveBeenCalledWith('s1');
  });

  it('clicking elsewhere while armed still closes the menu (disarms on reopen)', () => {
    const onDelete = vi.fn();
    const onClose = vi.fn();
    const { unmount } = render(
      <SessionContextMenu
        x={10} y={10} item={item}
        onResume={vi.fn()} onToggleFavorite={vi.fn()} onExport={vi.fn()}
        onDelete={onDelete} onClose={onClose}
      />,
    );
    // Arm confirmation, then click outside the menu.
    fireEvent.click(screen.getByText('Delete'));
    expect(screen.getByText(/confirm/i)).toBeInTheDocument();
    fireEvent.mouseDown(document.body);
    // Outside-click asks the parent to dismiss; nothing is deleted.
    expect(onClose).toHaveBeenCalled();
    expect(onDelete).not.toHaveBeenCalled();

    // The menu is remounted fresh on each open, so it reopens disarmed.
    unmount();
    render(
      <SessionContextMenu
        x={10} y={10} item={item}
        onResume={vi.fn()} onToggleFavorite={vi.fn()} onExport={vi.fn()}
        onDelete={onDelete} onClose={onClose}
      />,
    );
    expect(screen.getByText('Delete')).toBeInTheDocument();
    expect(screen.queryByText(/confirm/i)).not.toBeInTheDocument();
  });
});

// Escape-dismiss regression (JCEF OSR keyboard path). The menu opens on a
// right-click, which in the off-screen JCEF browser does NOT move AWT keyboard
// focus into Chromium — so the document-level keydown listener never fired and
// Escape looked dead (outside-click still worked). Fix: focus the menu on open +
// an element-level onKeyDown that catches Escape even if the document listener
// misses. The Kotlin OSR focus-grab (AgentCefPanel) delivers the keystroke to the
// page; these tests pin the webview half of the contract.
describe('SessionContextMenu focus + Escape', () => {
  function renderMenuWithClose(onClose = vi.fn()) {
    const utils = render(
      <SessionContextMenu
        x={10} y={10} item={item}
        onResume={vi.fn()} onToggleFavorite={vi.fn()} onExport={vi.fn()}
        onDelete={vi.fn()} onClose={onClose}
      />,
    );
    return { onClose, ...utils };
  }

  it('focuses the menu container on open (so it can receive keydown)', () => {
    renderMenuWithClose();
    expect(screen.getByTestId('session-context-menu')).toHaveFocus();
  });

  it('Escape on the menu element closes (load-bearing element handler)', () => {
    const { onClose } = renderMenuWithClose();
    fireEvent.keyDown(screen.getByTestId('session-context-menu'), { key: 'Escape' });
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('Escape on document still closes (belt — document listener retained)', () => {
    const { onClose } = renderMenuWithClose();
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('outside-click still closes', () => {
    const { onClose } = renderMenuWithClose();
    fireEvent.mouseDown(document.body);
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('does not trap focus: focus returns to body after the menu closes', () => {
    const { unmount } = renderMenuWithClose();
    expect(screen.getByTestId('session-context-menu')).toHaveFocus();
    unmount();
    expect(document.body).toHaveFocus();
  });

  it('Enter / Arrow keys on the container do not dismiss the menu', () => {
    const { onClose } = renderMenuWithClose();
    const menu = screen.getByTestId('session-context-menu');
    fireEvent.keyDown(menu, { key: 'Enter' });
    fireEvent.keyDown(menu, { key: 'ArrowDown' });
    expect(onClose).not.toHaveBeenCalled();
  });
});
