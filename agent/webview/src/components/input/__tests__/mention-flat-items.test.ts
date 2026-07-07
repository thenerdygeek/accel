/**
 * Bug 1 Defect 4 — buildMentionFlatItems is the single source of truth shared by
 * MentionDropdown (visible rows) and InputBar (keyboard-nav list). Pinning its pure
 * logic guarantees the highlighted index and the rendered rows can't diverge, and
 * that the default keyboard target (index 0) is the top-scored item.
 */
import { describe, it, expect } from 'vitest';
import { buildMentionFlatItems } from '../MentionDropdown';
import type { MentionSearchResult } from '@/bridge/types';

const RESULTS: MentionSearchResult[] = [
  { type: 'file',   label: 'foo.kt',      path: 'src/foo.kt' },
  { type: 'file',   label: 'bar.kt',      path: 'src/bar.kt' },
  { type: 'folder', label: 'foohelpers/', path: 'src/foohelpers' },
  { type: 'symbol', label: 'FooClass',    path: 'com.example.FooClass' },
];

describe('buildMentionFlatItems', () => {
  it('drops everything when the echoed query is behind the current query (staleness gate)', () => {
    expect(buildMentionFlatItems(RESULTS, 'foo', 'foob')).toEqual([]);
  });

  it('keeps only score>0 items for a non-empty query', () => {
    const labels = buildMentionFlatItems(RESULTS, 'foo', 'foo').map(i => i.label);
    expect(labels).toContain('foo.kt');
    expect(labels).toContain('FooClass');
    expect(labels).toContain('foohelpers/');
    expect(labels).not.toContain('bar.kt'); // scores 0 against "foo"
  });

  it('orders groups file → folder → symbol', () => {
    const types = buildMentionFlatItems(RESULTS, 'foo', 'foo').map(i => i.type);
    expect(types.indexOf('file')).toBeLessThan(types.indexOf('folder'));
    expect(types.indexOf('folder')).toBeLessThan(types.indexOf('symbol'));
  });

  it('puts the top-scored file at index 0 (the default keyboard target)', () => {
    expect(buildMentionFlatItems(RESULTS, 'foo', 'foo')[0]!.label).toBe('foo.kt');
  });

  it('returns open-tabs results unfiltered for the empty query (score=0 kept)', () => {
    const labels = buildMentionFlatItems(RESULTS, '', '').map(i => i.label);
    expect(labels).toEqual(
      expect.arrayContaining(['foo.kt', 'bar.kt', 'foohelpers/', 'FooClass']),
    );
  });

  it('is deterministic — InputBar and MentionDropdown get identical arrays for identical inputs', () => {
    const a = buildMentionFlatItems(RESULTS, 'foo', 'foo');
    const b = buildMentionFlatItems(RESULTS, 'foo', 'foo');
    expect(a).toEqual(b);
  });
});
