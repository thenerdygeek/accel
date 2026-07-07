/**
 * Bug 1 Fix 1 — insertChip must succeed when the caret is parked on the editor
 * ELEMENT (contenteditable does this after typing a run, right after a chip, or on a
 * fresh line), not only when it sits inside a text node. Before the fix insertChip
 * bailed with '' on the element case, so a full `#KEY-123` + Enter silently no-op'd
 * (the "press Enter twice" symptom) — and chipTypedTicket, which now keys on the
 * honest '' result, would have reported a false success.
 */
import { render } from '@testing-library/react';
import { describe, it, expect } from 'vitest';
import { createRef } from 'react';
import { RichInput, type RichInputHandle } from '../RichInput';

function setup() {
  const ref = createRef<RichInputHandle>();
  const { container } = render(<RichInput ref={ref} />);
  const editor = container.querySelector('[contenteditable]') as HTMLElement;
  return { ref, editor };
}

/** Park the caret on `container` at child-index `offset` (element-container case) or
 *  inside a text node at char `offset`. */
function placeCaret(container: Node, offset: number) {
  const sel = window.getSelection()!;
  const range = document.createRange();
  range.setStart(container, offset);
  range.collapse(true);
  sel.removeAllRanges();
  sel.addRange(range);
}

describe('RichInput.insertChip — caret container resolution', () => {
  it('inserts a ticket chip when the caret is parked on the editor ELEMENT (not a text node)', () => {
    const { ref, editor } = setup();
    editor.textContent = '#PROJ-123';
    // Element container, offset 1 = caret just after the "#PROJ-123" text node.
    placeCaret(editor, 1);

    const chipId = ref.current!.insertChip(
      { type: 'ticket', label: 'PROJ-123', path: 'PROJ-123' }, '#', 'pending',
    );

    expect(chipId).not.toBe('');
    const chip = editor.querySelector('[data-chip-id]');
    expect(chip).not.toBeNull();
    expect(chip!.getAttribute('data-mention-label')).toBe('PROJ-123');
  });

  it('still inserts when the caret IS inside the text node (baseline path unchanged)', () => {
    const { ref, editor } = setup();
    editor.textContent = '#PROJ-123';
    placeCaret(editor.firstChild!, 9); // inside the text node, at the end

    const chipId = ref.current!.insertChip(
      { type: 'ticket', label: 'PROJ-123', path: 'PROJ-123' }, '#', 'pending',
    );

    expect(chipId).not.toBe('');
    expect(editor.querySelector('[data-chip-id]')).not.toBeNull();
  });

  it('returns "" (honest failure) when the caret has no resolvable text node', () => {
    const { ref, editor } = setup();
    // Empty editor, caret on the element at offset 0 → nothing precedes it.
    placeCaret(editor, 0);

    const chipId = ref.current!.insertChip(
      { type: 'ticket', label: 'PROJ-1', path: 'PROJ-1' }, '#', 'pending',
    );

    expect(chipId).toBe('');
    expect(editor.querySelector('[data-chip-id]')).toBeNull();
  });
});
