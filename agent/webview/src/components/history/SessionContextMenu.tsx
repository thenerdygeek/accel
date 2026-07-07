import { MessageSquare, Star, Download, Trash2 } from 'lucide-react';
import { useEffect, useLayoutEffect, useRef, useState } from 'react';
import type { HistoryItem } from '../../bridge/types';
import { clampMenuPosition } from '@/lib/menuPosition';

interface SessionContextMenuProps {
  x: number;
  y: number;
  item: HistoryItem;
  onResume: (id: string) => void;
  onToggleFavorite: (id: string) => void;
  onExport: (id: string) => void;
  onDelete: (id: string) => void;
  onClose: () => void;
}

export function SessionContextMenu({
  x, y, item, onResume, onToggleFavorite, onExport, onDelete, onClose,
}: SessionContextMenuProps) {
  const menuRef = useRef<HTMLDivElement>(null);
  const [confirmingDelete, setConfirmingDelete] = useState(false);

  useEffect(() => {
    const handleClickOutside = (e: MouseEvent) => {
      if (menuRef.current && !menuRef.current.contains(e.target as Node)) {
        onClose();
      }
    };
    const handleEscape = (e: KeyboardEvent) => {
      if (e.key === 'Escape') onClose();
    };
    document.addEventListener('mousedown', handleClickOutside);
    document.addEventListener('keydown', handleEscape);
    return () => {
      document.removeEventListener('mousedown', handleClickOutside);
      document.removeEventListener('keydown', handleEscape);
    };
  }, [onClose]);

  // Measure the menu after mount and clamp it into the viewport. Estimated dims
  // (min-w-160, ~40px/item) are used for the very first paint before measurement.
  const [pos, setPos] = useState(() =>
    clampMenuPosition(x, y, 160, 40 * 4 + 8, window.innerWidth, window.innerHeight),
  );
  useLayoutEffect(() => {
    const el = menuRef.current;
    if (!el) return;
    const r = el.getBoundingClientRect();
    setPos(clampMenuPosition(x, y, r.width || 160, r.height || 168, window.innerWidth, window.innerHeight));
  }, [x, y]);

  // This webview runs in an OFF-SCREEN (windowless) JCEF browser. A right-click
  // does not move AWT keyboard focus into the Chromium component the way a
  // left-click does, so the document-level `keydown` listener above never sees
  // Escape (outside-click still works — mouse events forward regardless of focus).
  // Focusing the menu on open makes it the keydown target, so the element-level
  // `onKeyDown` below reliably catches Escape. Paired with the Kotlin-side
  // focus-grab in AgentCefPanel.createBrowser() that gives the OSR component AWT
  // focus so the keystroke reaches the page at all. Runs once on open.
  useLayoutEffect(() => {
    menuRef.current?.focus();
  }, []);

  const menuStyle: React.CSSProperties = {
    position: 'fixed',
    left: pos.left,
    top: pos.top,
    zIndex: 50,
  };

  const items = [
    {
      label: 'Resume',
      icon: <MessageSquare size={13} />,
      onClick: () => { onResume(item.id); onClose(); },
      className: 'text-[var(--fg)]',
    },
    {
      label: item.isFavorited ? 'Unfavorite' : 'Favorite',
      icon: <Star size={13} className={item.isFavorited ? 'fill-[var(--warning)] text-[var(--warning)]' : ''} />,
      onClick: () => { onToggleFavorite(item.id); onClose(); },
      className: 'text-[var(--fg)]',
    },
    {
      label: 'Export',
      icon: <Download size={13} />,
      onClick: () => { onExport(item.id); onClose(); },
      className: 'text-[var(--fg)]',
    },
    confirmingDelete
      ? {
          label: 'Confirm delete',
          icon: <Trash2 size={13} />,
          onClick: () => { onDelete(item.id); onClose(); },
          className: 'text-[var(--error)] font-medium',
        }
      : {
          label: 'Delete',
          icon: <Trash2 size={13} />,
          onClick: () => setConfirmingDelete(true),
          className: 'text-[var(--error)]',
        },
  ];

  return (
    <div
      ref={menuRef}
      style={menuStyle}
      // Focusable (tabIndex -1) so the focus effect above can move keyboard focus
      // here on a right-click open; `outline-none` hides the ring on the wrapper.
      tabIndex={-1}
      data-testid="session-context-menu"
      className="outline-none"
      onKeyDown={(e) => {
        // Load-bearing Escape handler: fires when focus is on the menu, even if
        // the document-level listener misses it (the JCEF focus quirk above).
        if (e.key === 'Escape') {
          e.preventDefault();
          e.stopPropagation();
          onClose();
        }
      }}
    >
      <div
        className="min-w-[160px] rounded-md border border-[var(--border)] bg-[var(--toolbar-bg)]
          shadow-lg overflow-hidden py-1"
      >
        {items.map((menuItem) => (
          <button
            key={menuItem.label}
            onClick={menuItem.onClick}
            className={`flex items-center gap-2 w-full px-3 py-1.5 text-[12px]
              hover:bg-[var(--hover-overlay-strong)] transition-colors duration-150
              ${menuItem.className}`}
          >
            {menuItem.icon}
            {menuItem.label}
          </button>
        ))}
      </div>
    </div>
  );
}
