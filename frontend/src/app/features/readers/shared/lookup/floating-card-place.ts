const WIDTH = 360;
const MAX_HEIGHT = 440;
/** With less on both sides, or in a window that got smaller, the card rather lies over the selection. */
const MIN_HEIGHT = 200;
const MARGIN = 8;

type FloatingCardPlace = {left: string; width: string; maxHeight: string} & ({top: string; bottom: null} | {top: null; bottom: string});

/** Below the selection if there is enough room or more than above it. In CSS, which keeps the card usable when the size of the window changes. */
export function floatingCardPlace(anchor: DOMRect, windowHeight: number): FloatingCardPlace {
  const above = clamp(anchor.top, windowHeight);
  const below = windowHeight - clamp(anchor.bottom, windowHeight);
  const isCovering = Math.max(above, below) < MIN_HEIGHT + 2 * MARGIN;
  const isBelow = !isCovering && (below >= MAX_HEIGHT + 2 * MARGIN || below >= above);
  const offset = isCovering ? MARGIN : windowHeight - (isBelow ? below : above) + MARGIN;
  const offsetInWindow = `min(${offset}px, 100dvh - ${MIN_HEIGHT + MARGIN}px)`;
  const center = anchor.left + anchor.width / 2;
  return {
    left: `clamp(${MARGIN}px, ${center - WIDTH / 2}px, max(${MARGIN}px, 100vw - ${WIDTH + MARGIN}px))`,
    width: `min(${WIDTH}px, 100vw - ${2 * MARGIN}px)`,
    maxHeight: `clamp(${MIN_HEIGHT}px, 100dvh - ${offset + MARGIN}px, ${MAX_HEIGHT}px)`,
    ...(isBelow ? {top: offsetInWindow, bottom: null} : {top: null, bottom: offsetInWindow}),
  };
}

function clamp(value: number, max: number): number {
  return Math.min(Math.max(value, 0), max);
}
