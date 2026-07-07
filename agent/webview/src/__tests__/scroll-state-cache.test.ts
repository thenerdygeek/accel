import { describe, expect, it } from 'vitest';
import { ScrollStateCache } from '@/lib/scrollStateCache';

describe('ScrollStateCache (S6)', () => {
  it('stores and returns a snapshot by key', () => {
    const c = new ScrollStateCache();
    const snap = { scrollTop: 320, ranges: [] } as any;
    c.set('k1', snap);
    expect(c.get('k1')).toBe(snap);
    expect(c.get('missing')).toBeUndefined();
  });

  it('latest-wins per key', () => {
    const c = new ScrollStateCache();
    c.set('k1', { scrollTop: 1, ranges: [] } as any);
    c.set('k1', { scrollTop: 2, ranges: [] } as any);
    expect(c.get('k1')!.scrollTop).toBe(2);
  });

  it('clear() drops everything', () => {
    const c = new ScrollStateCache();
    c.set('k1', { scrollTop: 1, ranges: [] } as any);
    c.clear();
    expect(c.get('k1')).toBeUndefined();
  });
});
