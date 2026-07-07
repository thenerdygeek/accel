/**
 * Clamp a context-menu origin so the menu stays inside the viewport.
 * Overflowing the right/bottom edge shifts the menu back by its own size;
 * the result is floored at `margin` so a menu larger than the viewport still
 * starts on-screen. Pure — unit-tested, no DOM access.
 */
export function clampMenuPosition(
  x: number,
  y: number,
  menuWidth: number,
  menuHeight: number,
  viewportWidth: number,
  viewportHeight: number,
  margin = 8,
): { left: number; top: number } {
  const maxLeft = Math.max(margin, viewportWidth - menuWidth - margin);
  const maxTop = Math.max(margin, viewportHeight - menuHeight - margin);
  return {
    left: Math.max(margin, Math.min(x, maxLeft)),
    top: Math.max(margin, Math.min(y, maxTop)),
  };
}
