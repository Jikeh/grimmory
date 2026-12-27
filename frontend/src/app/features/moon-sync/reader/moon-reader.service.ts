import {computed, inject, Injectable, signal} from '@angular/core';
import {injectMutation, QueryClient} from '@tanstack/angular-query';
import {Subject} from 'rxjs';

import {changesHighlights, MoonSyncCommandService} from '../data/moon-sync-command.service';
import type {ReaderPlace, MoonReaderFile, MoonReaderOpening, MoonReaderPlace, MoonReaderSync} from '../data/moon-sync.models';
import {MoonSyncQueryService} from '../data/moon-sync-query.service';

const TOO_LATE = Symbol('too late');
/** In milliseconds. */
const JUMP_WAIT = 5000;
/** In milliseconds, for Grimmory's own server to say whether to ask Moon+ and how long to wait for that. */
const SERVER_WAIT = 3000;

/** In milliseconds: how long pages someone turns while Moon+ is looked for can go unsaved. */
const UNSAVED_WAIT = 10_000;
/** In milliseconds after the book is open: later than that, nobody expects its page to move any more. */
const MOVE_WAIT = 10_000;

/**
 * The reader's saving of its place. Grimmory takes a page that is saved for one that was read just now, newer than Moon+'s, and
 * the page's own sync may be comparing them at that moment.
 */
export interface ReaderSaving {
  /** Saves nothing from now on. */
  hold(): void;
  /**
   * Goes on holding back only the page that was opened, until someone turns to another one.
   *
   * @returns whether that is the one that is shown
   */
  holdOpenedOnly(): boolean;
  /** Saves pages again, beginning with the one that is shown or with the next one. */
  release(options: {readonly saveShown: boolean}): void;
}

/** Null when it fails, or takes too long. */
function within<T>(milliseconds: number, answer: Promise<T>): Promise<T | null> {
  return Promise.race([answer.catch(() => null), new Promise<null>(resolve => setTimeout(() => resolve(null), milliseconds))]);
}

/**
 * Finds out where Moon+ is before a reader opens a book, and has someone choose when that is well away from Grimmory's place.
 * For one reader, which provides it: {@link look} as early as it can, {@link placeToOpen} before it opens the book, and it shows
 * `app-moon-jump-prompt` while there is an {@link offer}. Part of that component, so it holds the mutations, and the question
 * that is open.
 */
@Injectable()
export class MoonReaderService {
  private readonly client = inject(QueryClient);
  private readonly queries = inject(MoonSyncQueryService);
  private readonly commands = inject(MoonSyncCommandService);
  private readonly looking = injectMutation(() => this.commands.openReader());
  private readonly jumping = injectMutation(() => this.commands.jump());
  private readonly staying = injectMutation(() => this.commands.stay());
  private readonly highlighting = injectMutation(() => this.commands.pullHighlights());

  private file: MoonReaderFile | null = null;
  private openedAt: MoonReaderOpening | null = null;
  private found: Promise<MoonReaderPlace | null> = Promise.resolve(null);
  private deadline: Promise<unknown> = this.found;
  private isLate = false;
  /** Someone wants the book first, and the question then. */
  private neverWaits = false;
  private saving: ReaderSaving | null = null;
  private saveAnyway?: ReturnType<typeof setTimeout>;
  /** Settles once Moon+ was told to stay, or that failed. */
  private told: Promise<unknown> = Promise.resolve();
  private answer: ((place: ReaderPlace | null) => void) | null = null;

  private readonly _offer = signal<MoonReaderPlace | null>(null);
  /** Moon+'s position, while someone is to choose. */
  readonly offer = this._offer.asReadonly();
  /** The reader is about to go to Moon+'s position. */
  readonly isJumping = computed(() => this.jumping.isPending() || this.looking.isPending());

  private readonly lateJumps = new Subject<ReaderPlace>();
  /** Where to go after all, when Moon+'s position came after the book was opened. */
  readonly lateJumps$ = this.lateJumps.asObservable();

  private readonly highlightsChanged = new Subject<void>();
  /** Moon+ had new or changed highlights, and Grimmory has them now. The reader can have loaded them before that, or not at all yet. */
  readonly highlightsChanged$ = this.highlightsChanged.asObservable();

  /** Starts looking. How long the reader waits counts from here: it has the book to load, too. */
  look(file: MoonReaderFile, opening: MoonReaderOpening, saving: ReaderSaving): void {
    this.file = file;
    this.saving = saving;
    this.openedAt = opening;
    const start = Date.now();
    const sync: Promise<MoonReaderSync | null> = this.client.query(this.queries.reader(file)).catch(() => null);
    this.found = sync.then(answer => {
      this.neverWaits = answer?.waitSeconds === 0;
      return answer?.synced ? this.looking.mutateAsync({...file, opening}) : null;
    }).catch(() => null);
    void sync.then(answer => answer?.highlights ? this.pullHighlights(file) : undefined);
    this.deadline = within(SERVER_WAIT, sync).then(answer =>
      new Promise(resolve => setTimeout(resolve, start + (answer?.waitSeconds ?? 0) * 1000 - Date.now())));
  }

  private async pullHighlights(file: MoonReaderFile): Promise<void> {
    const entries = await this.highlighting.mutateAsync(file).catch(() => []);
    if (changesHighlights(entries)) {
      this.highlightsChanged.next();
    }
  }

  /**
   * The place in Moon+ that the reader is to open, or null for its own: once Moon+ has answered, or the wait is over, and
   * someone has chosen if they are asked. If it takes longer, they are asked later.
   */
  async placeToOpen(): Promise<ReaderPlace | null> {
    const found = await Promise.race([this.found, this.deadline.then(() => TOO_LATE)]);
    if (typeof found === 'symbol' || found?.ask && this.neverWaits) {
      this.isLate = true;
      this.saving?.hold();
      this.saveAnyway = setTimeout(() => this.saving?.holdOpenedOnly(), UNSAVED_WAIT);
      return null;
    }
    return found?.ask ? this.ask(found) : found;
  }

  /** The book is open: someone can be asked now if Moon+ took too long before. */
  async opened(): Promise<void> {
    if (!this.isLate) {
      return;
    }
    this.isLate = false;
    const openedAt = Date.now();
    const found = await this.found;
    const isSoon = Date.now() - openedAt < MOVE_WAIT;
    clearTimeout(this.saveAnyway);
    const isOnlyOpened = this.saving?.holdOpenedOnly();
    if (found && !found.ask) {
      // A place nearby that was taken over. It isn't worth moving the page someone is reading, nor is that page worth saving over it.
      if (isSoon && isOnlyOpened) {
        this.saving?.release({saveShown: false});
        this.lateJumps.next(found);
      }
      return;
    }
    const place = found && await this.ask(isOnlyOpened ? found : {...found, sentToMoon: found.pagesSentToMoon});
    if (place) {
      this.saving?.release({saveShown: false});
      this.lateJumps.next(place);
    } else {
      await this.told;
      this.saving?.release({saveShown: true});
    }
  }

  /** @param current where the reader is; null before the book is open */
  async jump(current: MoonReaderOpening | null): Promise<void> {
    const offer = this._offer();
    if (!offer || !this.file || this.isJumping()) {
      return;
    }
    // Another sync of the book can take minutes to fail, and this one waits for it. The next one finds Grimmory at the place shown.
    const done = await within(JUMP_WAIT, this.jumping.mutateAsync({...this.file, moonPlace: offer.moonPlace}));
    // Nothing was done: the question was settled outside this reader, and Moon+ can be somewhere else by now.
    const opening = current ?? this.openedAt;
    const now = done?.length === 0 && opening ? await within(JUMP_WAIT, this.looking.mutateAsync({...this.file, opening})) : null;
    if (now?.ask && now.moonPlace !== offer.moonPlace) {
      this._offer.set(now);
    } else {
      this.close(offer.dryRun ? null : now ?? offer);
    }
  }

  /** Doesn't keep anyone from reading until Moon+ was told. */
  stay(): void {
    const offer = this._offer();
    if (offer && this.file && !this.isJumping()) {
      this.told = this.staying.mutateAsync({...this.file, moonPlace: offer.moonPlace}).catch(() => null);
      this.close(null);
    }
  }

  /** Stays for now. Nothing is remembered: the next time the book is opened they are asked again, unless a sync has decided it. */
  decideLater(): void {
    if (!this.isJumping()) {
      this.close(null);
    }
  }

  private ask(found: MoonReaderPlace): Promise<ReaderPlace | null> {
    this._offer.set(found);
    return new Promise(resolve => {
      this.answer = resolve;
    });
  }

  private close(place: ReaderPlace | null): void {
    this._offer.set(null);
    this.answer?.(place);
    this.answer = null;
  }
}
