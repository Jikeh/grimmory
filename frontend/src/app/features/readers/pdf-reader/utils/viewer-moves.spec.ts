import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest';

import {ViewerMoves} from './viewer-moves';

describe('ViewerMoves', () => {
  let moves: ViewerMoves;

  beforeEach(() => {
    vi.useFakeTimers();
    moves = new ViewerMoves();
    moves.sent();
  });

  afterEach(() => {
    moves.stop();
    vi.useRealTimers();
  });

  it('takes no page that the viewer names on its way to where it was sent', () => {
    for (const page of [5, 12, 20, 21]) {
      vi.advanceTimersByTime(900);
      expect(moves.isGoneTo(page)).toBe(false);
    }
  });

  it('takes any page once someone did something, also the one that it named before', () => {
    expect(moves.isGoneTo(21)).toBe(false);

    moves.touched();

    expect(moves.isGoneTo(21)).toBe(true);
    moves.sent();
    expect(moves.isGoneTo(21)).toBe(false);
  });

  it('takes another page once the viewer has settled, whatever moved it', () => {
    moves.isGoneTo(21);
    vi.advanceTimersByTime(1000);

    expect(moves.isGoneTo(21), 'as after the window got another size').toBe(false);
    expect(moves.isGoneTo(22)).toBe(true);
  });
});
