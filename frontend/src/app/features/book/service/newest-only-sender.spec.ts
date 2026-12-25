import {EMPTY, of, throwError} from 'rxjs';
import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest';

import {NewestOnlySender} from './newest-only-sender';

/** What `HttpClient` doesn't do. The rest is in the tests of `BookPatchService`. */
describe('NewestOnlySender', () => {
  const send = vi.fn();
  const giveUp = vi.fn();

  beforeEach(() => {
    vi.useFakeTimers();
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.resetAllMocks();
  });

  it.each([
    ['is there at once', of(null)],
    ['is empty', EMPTY],
  ])('goes on when an answer %s', (_, answer) => {
    send.mockReturnValue(answer);
    const sender = new NewestOnlySender<number>(send, giveUp);

    sender.next(1);
    expect(sender.unsent).toBeNull();
    sender.next(2);

    expect(send.mock.calls).toEqual([[1], [2]]);
  });

  it('tries again when an error is there at once', () => {
    send.mockReturnValueOnce(throwError(() => new Error('no'))).mockReturnValue(of(null));
    const sender = new NewestOnlySender<number>(send, giveUp);

    sender.next(1);
    expect(sender.unsent).toBe(1);
    vi.advanceTimersByTime(2_000);

    expect(send.mock.calls).toEqual([[1], [1]]);
    expect(sender.unsent).toBeNull();
    expect(giveUp).not.toHaveBeenCalled();
  });
});
