/**
 * Bug 1 (# / @ ticket autocomplete inconsistency) — unit coverage for the pure,
 * DOM-light logic RichInput exposes:
 *   - detectTrigger      (Defect 1: @/#// detection incl. ZWSP-after-chip)
 *   - textBeforeCaret    (Defect 1: caret container resolution — text node OR element)
 *   - parsePastedTickets (Defect 5: paste recognises a bare `PROJ-123`, not only `#PROJ-123`)
 *
 * Live JCEF keyboard/paste behavior is verified separately by cowork; these pin the
 * decision logic those flows depend on.
 */
import { describe, it, expect } from 'vitest';
import { detectTrigger, textBeforeCaret, parsePastedTickets, resolveCaretTextNode } from '../RichInput';

describe('detectTrigger (Bug 1 Defect 1 — trigger detection)', () => {
  it('detects an @ mention trigger and its query', () => {
    expect(detectTrigger('hello @fil')).toEqual({ type: '@', query: 'fil' });
  });

  it('detects @ with an empty query (just typed @)', () => {
    expect(detectTrigger('@')).toEqual({ type: '@', query: '' });
  });

  it('detects a # ticket trigger and its query', () => {
    expect(detectTrigger('#PROJ-1')).toEqual({ type: '#', query: 'PROJ-1' });
  });

  it('detects # with an empty query (first char)', () => {
    expect(detectTrigger('#')).toEqual({ type: '#', query: '' });
  });

  it('detects a / skill trigger at the start of the run', () => {
    expect(detectTrigger('/tdd')).toEqual({ type: '/', query: 'tdd' });
  });

  it('detects a / skill trigger after whitespace', () => {
    expect(detectTrigger('run /td')).toEqual({ type: '/', query: 'td' });
  });

  it('strips a leading zero-width space before # (caret parked right after a chip)', () => {
    expect(detectTrigger('​#AB')).toEqual({ type: '#', query: 'AB' });
  });

  it('opens the / skill dropdown when the slash follows a chip ZWSP', () => {
    expect(detectTrigger('​/sk')).toEqual({ type: '/', query: 'sk' });
  });

  it('does NOT trigger on a path-internal slash', () => {
    expect(detectTrigger('foo/bar')).toBeNull();
  });

  it('returns null for plain prose', () => {
    expect(detectTrigger('hello world')).toBeNull();
  });

  it('returns null for the empty string', () => {
    expect(detectTrigger('')).toBeNull();
  });

  it('resolves the token at the caret when several trigger chars appear', () => {
    // The @ token is the one anchored at the end (the caret) — it wins.
    expect(detectTrigger('#foo @bar')).toEqual({ type: '@', query: 'bar' });
  });
});

describe('textBeforeCaret (Bug 1 Defect 1 — caret container resolution)', () => {
  it('returns text before the offset when the caret is inside a text node', () => {
    const t = document.createTextNode('hello #PR');
    expect(textBeforeCaret(t, 9)).toBe('hello #PR');
    expect(textBeforeCaret(t, 6)).toBe('hello ');
  });

  it('resolves the preceding text node when the caret container is an element', () => {
    // contenteditable frequently parks the caret on the block <div> just after a
    // text run — range.startContainer is the element, offset a child index.
    const div = document.createElement('div');
    div.appendChild(document.createTextNode('#PROJ'));
    expect(textBeforeCaret(div, 1)).toBe('#PROJ');
  });

  it('returns "" when the caret sits at the very start of an element (offset 0)', () => {
    const div = document.createElement('div');
    div.appendChild(document.createTextNode('x'));
    expect(textBeforeCaret(div, 0)).toBe('');
  });

  it('returns "" when the node before the caret is a chip element, not text', () => {
    const div = document.createElement('div');
    const chip = document.createElement('span');
    chip.textContent = 'CHIP';
    div.appendChild(chip);
    expect(textBeforeCaret(div, 1)).toBe('');
  });

  it('composes with detectTrigger to fire even when the container is an element (Defect 1 core)', () => {
    const div = document.createElement('div');
    div.appendChild(document.createTextNode('@fi'));
    expect(detectTrigger(textBeforeCaret(div, 1))).toEqual({ type: '@', query: 'fi' });
  });
});

describe('resolveCaretTextNode (Bug 1 Fix 1 — shared caret resolution for insertChip)', () => {
  it('returns the text node + offset unchanged when the caret is inside a text node', () => {
    const t = document.createTextNode('#PROJ-123');
    const r = resolveCaretTextNode(t, 9);
    expect(r).not.toBeNull();
    expect(r!.node).toBe(t);
    expect(r!.offset).toBe(9);
  });

  it('resolves an ELEMENT-container caret to the preceding text node with offset at its end', () => {
    // This is the case insertChip used to bail on — caret parked on the <div> after
    // "#PROJ-123" (element container, child index 1). Now it resolves so the chip inserts.
    const div = document.createElement('div');
    const t = document.createTextNode('#PROJ-123');
    div.appendChild(t);
    const r = resolveCaretTextNode(div, 1);
    expect(r).not.toBeNull();
    expect(r!.node).toBe(t);
    expect(r!.offset).toBe(9); // end of "#PROJ-123"
  });

  it('returns null when the caret is at the start of an element (offset 0, no preceding node)', () => {
    const div = document.createElement('div');
    div.appendChild(document.createTextNode('x'));
    expect(resolveCaretTextNode(div, 0)).toBeNull();
  });

  it('returns null when the node before the caret is an element (chip), not text', () => {
    const div = document.createElement('div');
    const chip = document.createElement('span');
    chip.textContent = 'CHIP';
    div.appendChild(chip);
    expect(resolveCaretTextNode(div, 1)).toBeNull();
  });
});

describe('parsePastedTickets (Bug 1 Defect 5 — paste recognition)', () => {
  it('recognises a bare single ticket key (the normal Jira-copy payload)', () => {
    const m = parsePastedTickets('PROJ-123');
    expect(m).toHaveLength(1);
    expect(m[0]).toMatchObject({ key: 'PROJ-123', start: 0, end: 8 });
  });

  it('recognises a bare key with surrounding whitespace, keying only the trimmed span', () => {
    const m = parsePastedTickets('  ABC-9\n');
    expect(m).toHaveLength(1);
    expect(m[0]!.key).toBe('ABC-9');
    expect(m[0]!.start).toBe(2); // points at the key, not the leading whitespace
  });

  it('recognises a #-prefixed single key and upper-cases it', () => {
    const m = parsePastedTickets('#proj-7');
    expect(m).toHaveLength(1);
    expect(m[0]!.key).toBe('PROJ-7');
  });

  it('matches #-prefixed keys embedded in longer text', () => {
    const m = parsePastedTickets('see #PROJ-1 and #ABC-22 today');
    expect(m.map(x => x.key)).toEqual(['PROJ-1', 'ABC-22']);
  });

  it('does NOT match a bare key embedded in prose (the # guards against false positives)', () => {
    expect(parsePastedTickets('look at PROJ-9 please')).toEqual([]);
    expect(parsePastedTickets('encoded as utf-8 here')).toEqual([]);
  });

  it('returns empty for text with no ticket references', () => {
    expect(parsePastedTickets('just some words')).toEqual([]);
  });
});
