import {HttpErrorResponse} from '@angular/common/http';
import {type Observable, type Subscription, timeout, timer} from 'rxjs';

/** In milliseconds. About two minutes in all, enough for a server that restarts. */
const RETRY_DELAYS = [2_000, 5_000, 10_000, 20_000, 30_000, 60_000];
/** In milliseconds, by the clock: a browser that was asleep goes on with its timers hours later. */
const TOO_OLD = 150_000;
/**
 * In milliseconds: a connection can die without anyone being told, and everything newer waits for it. A server that is only this
 * slow can still finish an older value after a newer one.
 */
const ANSWER_WAIT = 30_000;

/** What the server refuses it refuses again. */
const REFUSED = [400, 401, 403];

interface Entry<T> {
  readonly value: T;
  readonly since: number;
}

/**
 * Sends values one after the other, so that an older one never arrives after a newer one. Of those that come while one is on its
 * way only the newest is sent. One that couldn't be sent is tried again for a while, unless there is a newer one.
 */
export class NewestOnlySender<T> {
  private sending: Entry<T> | null = null;
  private waiting: Entry<T> | null = null;
  private failed: {readonly entry: Entry<T>; readonly retries: number; readonly timer: Subscription} | null = null;
  /** Of {@link sending}: it is to be forgotten if it fails. */
  private isDropped = false;

  /** @param giveUp called with a value that couldn't be sent, when there is no newer one */
  constructor(private readonly send: (value: T) => Observable<unknown>, private readonly giveUp: (value: T, error?: unknown) => void) {
  }

  next(value: T): void {
    const entry = {value, since: Date.now()};
    this.forgetFailed();
    if (this.sending) {
      this.waiting = entry;
    } else {
      this.start(entry, 0);
    }
  }

  /** The newest value that isn't sent yet. */
  get unsent(): T | null {
    const entry = this.waiting ?? this.failed?.entry ?? (this.isDropped ? null : this.sending);
    return entry && !this.isTooOld(entry) ? entry.value : null;
  }

  /** Doesn't wait any longer with what is to be tried again. */
  tryAgainNow(): void {
    this.tryAgain(0);
  }

  private tryAgain(delaysOver: number): void {
    const failed = this.failed;
    this.forgetFailed();
    if (failed && this.isTooOld(failed.entry)) {
      this.giveUp(failed.entry.value);
    } else if (failed) {
      this.start(failed.entry, failed.retries + delaysOver);
    }
  }

  /** Forgets everything. What is on its way still arrives, or isn't tried again. */
  drop(): void {
    this.forgetFailed();
    this.waiting = null;
    this.isDropped = this.sending !== null;
  }

  /** @param retries how many of the {@link RETRY_DELAYS} are over */
  private start(entry: Entry<T>, retries: number): void {
    this.sending = entry;
    this.isDropped = false;
    this.send(entry.value).pipe(timeout(ANSWER_WAIT)).subscribe({
      complete: () => this.goOn(),
      error: (error: unknown) => {
        const isRefused = error instanceof HttpErrorResponse && REFUSED.includes(error.status);
        const {isDropped} = this;
        if (this.goOn() || isDropped) {
          return;
        }
        if (isRefused || retries === RETRY_DELAYS.length || this.isTooOld(entry)) {
          this.giveUp(entry.value, error);
        } else {
          this.failed = {entry, retries, timer: timer(RETRY_DELAYS[retries]).subscribe(() => this.tryAgain(1))};
        }
      },
    });
  }

  /** @returns whether there was a newer value */
  private goOn(): boolean {
    const next = this.waiting;
    this.sending = null;
    this.waiting = null;
    this.isDropped = false;
    if (next && this.isTooOld(next)) {
      this.giveUp(next.value);
    } else if (next) {
      this.start(next, 0);
    }
    return next !== null;
  }

  /** The server takes any place it gets for one that was read just now, and someone can have read on elsewhere by then. */
  private isTooOld({since}: Entry<T>): boolean {
    return Date.now() - since > TOO_OLD;
  }

  private forgetFailed(): void {
    this.failed?.timer.unsubscribe();
    this.failed = null;
  }
}
