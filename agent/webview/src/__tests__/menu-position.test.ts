import { describe, expect, it } from 'vitest';
import { clampMenuPosition } from '@/lib/menuPosition';

describe('clampMenuPosition (S10)', () => {
  it('leaves an in-bounds position unchanged', () => {
    expect(clampMenuPosition(10, 10, 160, 140, 1000, 800)).toEqual({ left: 10, top: 10 });
  });
  it('flips left when the menu would overflow the right edge', () => {
    // x=980, width=160, vw=1000 → right edge 1140 > 1000-8 → left = 1000-160-8 = 832
    expect(clampMenuPosition(980, 10, 160, 140, 1000, 800).left).toBe(832);
  });
  it('flips up when the menu would overflow the bottom edge', () => {
    expect(clampMenuPosition(10, 780, 160, 140, 1000, 800).top).toBe(800 - 140 - 8);
  });
  it('never returns a negative coordinate (menu larger than viewport)', () => {
    const p = clampMenuPosition(50, 50, 400, 400, 300, 300);
    expect(p.left).toBeGreaterThanOrEqual(8);
    expect(p.top).toBeGreaterThanOrEqual(8);
  });
});
