import {describe, expect, it} from 'vitest';

import {skippedAs} from './skipped-as';

describe('skippedAs', () => {
  it.each([
    ['at the start', '0@0#0', 0.4, 'BACKWARDS'],
    ['on the first page of a short PDF', '0', 10, 'BACKWARDS'],
    ['further on, where Moon+ may not have known the place', '3@0#120', 10, 'FAR_BACK'],
  ] as const)('tells why a position was left alone: %s', (_, moonPlace, incomingPercent, reason) => {
    expect(skippedAs({result: 'BACKWARDS', moonPlace, incomingPercent})).toBe(reason);
  });
});
