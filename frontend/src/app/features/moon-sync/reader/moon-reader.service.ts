import {computed, DestroyRef, DOCUMENT, inject, Injectable, signal} from '@angular/core';
import {injectMutation, QueryClient} from '@tanstack/angular-query';
import {Subject} from 'rxjs';

import {changesHighlights, MoonSyncCommandService} from '../data/moon-sync-command.service';
import type {ReaderPlace, MoonReaderFile, MoonReaderOpening, MoonReaderPlace, MoonReaderSync, PlaceAfterUndo} from '../data/moon-sync.models';
import {MoonSyncQueryService} from '../data/moon-sync-query.service';

type FoundPlace = MoonReaderPlace | PlaceAfterUndo;

const TOO_LATE = Symbol('too late');
/** In milliseconds. */
const JUMP_WAIT = 5000;
/** In milliseconds, for Grimmory's own server to say whether to ask Moon+ and how long to wait for that. */
const SERVER_WAIT = 3000;

/** In milliseconds: how long pages someone turns while Moon+ is looked for can go unsaved. */
const UNSAVED_WAIT = 10_000;
/** In milliseconds after the book is open, or back in view: later than that, nobody expects its page to move any more. */
const MOVE_WAIT = 10_000;
/** In milliseconds: nobody has read in Moon+ while the reader was out of view for less, and its pages aren't to be held back each time. */
const AWAY = 10_000;

/**
 * The reader's saving of its place. Grimmory takes a page that is saved for one that was read just now, newer than Moon+'s, and
 * the page's own sync may be comparing them at that moment.
 */
export interface ReaderSaving {
  /** Saves nothing from now on. */
  hold(): void;
  /** As {@link hold}, and forgets the page that is shown: someone undid it, and the reader goes back to where Grimmory is. */
  leave(): void;
  /**
   * Goes on holding back only the page that was opened, or shown when {@link hold} began, until someone turns to another one.
   *
   * @returns whether that is the one that is shown
   */
  holdOpenedOnly(): boolean;
  /** Saves pages again, beginning with the one that is shown or with the next one. */
  release(options: {readonly saveShown: boolean}): void;
  /** Saves pages again, and the one that is shown in any case, also when it was saved before. Settles once Grimmory has it, or that failed. */
  releaseAndSaveAgain(): Promise<void>;
}

/** Null when it fails, or takes too long. */
function within<T>(milliseconds: number, answer: Promise<T>): Promise<T | null> {
  return Promise.race([answer.catch(() => null), new Promise<null>(resolve => setTimeout(() => resolve(null), milliseconds))]);
}

/**
 * Finds out where Moon+ is before a reader opens a book, and has someone choose when that is well away from Grimmory's place.
 * For one reader, which provides it: {@link look} as early as it can, {@link placeToOpen} before it opens the book, and it shows
 * `app-moon-jump-prompt` while there is an {@link offer}. Once it has said that the book is {@link opened}, this looks again each time
 * that the reader comes back into view after a while. Part of that component, so it holds the mutations, and the question that is open.
 */
@Injectable()
export class MoonReaderService {
  private readonly client = inject(QueryClient);
  private readonly queries = inject(MoonSyncQueryService);
  private readonly commands = inject(MoonSyncCommandService);
  private readonly looking = injectMutation(() => this.commands.openReader());
  private readonly jumping = injectMutation(() => this.commands.jump());
  private readonly staying = injectMutation(() => this.commands.stay());
  private readonly highlighting = injectMutation(() => this.commands.syncHighlights());

  private file: MoonReaderFile | null = null;
  private openedAt: MoonReaderOpening | null = null;
  private found: Promise<FoundPlace | null> = Promise.resolve(null);
  private deadline: Promise<unknown> = this.found;
  private isLate = false;
  /** From the first look until the book is open, and while it looks again; until someone has answered if they are asked. */
  private isBusy = true;
  /** Whether the last look was a later one, and not that before the book opened. */
  private stayedOpen = false;
  /** Until the server says otherwise. */
  private isSynced = true;
  private current: () => MoonReaderOpening | null = () => null;
  /** Since when the reader is out of view. */
  private hiddenSince: number | null = null;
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
  /** Where to go after all, once the book is open: to Moon+'s position, or to Grimmory's after an undo. */
  readonly lateJumps$ = this.lateJumps.asObservable();

  private readonly highlightsChanged = new Subject<void>();
  /** Moon+ had new or changed highlights, and Grimmory has them now. The reader can have loaded them before that, or not at all yet. */
  readonly highlightsChanged$ = this.highlightsChanged.asObservable();

  constructor() {
    const document = inject(DOCUMENT);
    const noticeVisibility = () => this.noticeVisibility(document.hidden);
    noticeVisibility();
    document.addEventListener('visibilitychange', noticeVisibility);
    inject(DestroyRef).onDestroy(() => document.removeEventListener('visibilitychange', noticeVisibility));
  }

  private noticeVisibility(isHidden: boolean): void {
    if (isHidden) {
      this.hiddenSince ??= Date.now();
      return;
    }
    const wasAway = this.hiddenSince !== null && Date.now() - this.hiddenSince >= AWAY;
    this.hiddenSince = null;
    if (wasAway) {
      void this.lookAgain();
    }
  }

  /** Starts looking. How long the reader waits counts from here: it has the book to load, too. */
  look(file: MoonReaderFile, opening: MoonReaderOpening, saving: ReaderSaving): void {
    this.file = file;
    this.saving = saving;
    this.openedAt = opening;
    this.isBusy = true;
    this.stayedOpen = false;
    const start = Date.now();
    const sync: Promise<MoonReaderSync | null> = this.client.query(this.queries.reader(file)).catch(() => null);
    this.found = sync.then(answer => {
      this.neverWaits = answer?.waitSeconds === 0;
      this.isSynced = answer?.synced ?? true;
      return answer?.synced ? this.find(file, opening) : null;
    });
    void sync.then(answer => answer?.highlights ? this.syncHighlights(file) : undefined);
    this.deadline = within(SERVER_WAIT, sync).then(answer =>
      new Promise(resolve => setTimeout(resolve, start + (answer?.waitSeconds ?? 0) * 1000 - Date.now())));
  }

  /** Null when it fails, too. */
  private find(file: MoonReaderFile, opening: MoonReaderOpening): Promise<FoundPlace | null> {
    return this.looking.mutateAsync({...file, opening, stayedOpen: this.stayedOpen}).catch(() => null);
  }

  private async syncHighlights(file: MoonReaderFile): Promise<void> {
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
      this.holdPages();
      return null;
    }
    return found?.ask ? this.ask(found) : found;
  }

  private holdPages(): void {
    this.saving?.hold();
    this.limitHold();
  }

  private limitHold(): void {
    clearTimeout(this.saveAnyway);
    this.saveAnyway = setTimeout(() => this.saving?.holdOpenedOnly(), UNSAVED_WAIT);
  }

  /**
   * The book is open: someone can be asked now if Moon+ took too long before.
   *
   * @param current where the reader is, at any time from now on; null when it can't say
   */
  async opened(current: () => MoonReaderOpening | null): Promise<void> {
    this.current = current;
    if (this.isLate) {
      this.isLate = false;
      const openedAt = Date.now();
      await this.goWhereItIs(await this.found, {shownSince: openedAt});
    }
    this.isBusy = false;
  }

  /** Someone is back at a book that was open all along, and can have read on in Moon+, or undone a sync on the book's page. */
  private async lookAgain(): Promise<void> {
    const {file} = this;
    const opening = this.current();
    if (!file || !opening || !this.isSynced || this.isBusy) {
      return;
    }
    this.isBusy = true;
    this.stayedOpen = true;
    this.holdPages();
    const backSince = Date.now();
    const found = await this.find(file, opening);
    if (found?.undone) {
      // No page that was turned to from the undone place counts either.
      this.saving?.leave();
      this.limitHold();
      this.lateJumps.next(found);
      const shownSince = Date.now();
      const fromThere = await this.find(file, {cfi: found.cfi, page: found.page, percentage: found.percent});
      await this.goWhereItIs(fromThere, {shownSince, isRestored: true});
    } else {
      await this.goWhereItIs(found, {shownSince: backSince});
    }
    this.isBusy = false;
  }

  /**
   * To Moon+'s position, if it is nearby or someone chooses that.
   *
   * @param shownSince when someone began to look at the page that is shown, or came back to it
   * @param isRestored that page is the one before an undo: it isn't saved until someone turns to another one
   */
  private async goWhereItIs(found: FoundPlace | null, {shownSince, isRestored = false}: {shownSince: number; isRestored?: boolean}): Promise<void> {
    const isSoon = Date.now() - shownSince < MOVE_WAIT;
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
    const place = found && await this.ask(isOnlyOpened && !this.savesBeforeStaying(found) ? found : {...found, sentToMoon: found.pagesSentToMoon});
    if (place) {
      this.saving?.release({saveShown: false});
      this.lateJumps.next(place);
    } else {
      await this.told;
      if (!isRestored) {
        // When the book stayed open, Grimmory has that page, or went on without it.
        this.saving?.release({saveShown: !this.stayedOpen});
      }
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
    const now = done?.length === 0 && opening ? await within(JUMP_WAIT, this.find(this.file, opening)) : null;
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
      const stay = {...this.file, moonPlace: offer.moonPlace};
      // If that fails, Moon+ isn't told either: it would get another place.
      const saved = this.saving && this.savesBeforeStaying(offer) ? this.saving.releaseAndSaveAgain() : Promise.resolve();
      this.told = saved.then(() => this.staying.mutateAsync(stay)).catch(() => null);
      this.close(null);
    }
  }

  /** Several syncs can have gone by without a reader that stayed open: staying is about the page that is shown, and Grimmory doesn't have that then. */
  private savesBeforeStaying(place: MoonReaderPlace): boolean {
    return this.stayedOpen && !place.readerPlaceKept && !place.dryRun;
  }

  /** Stays for now. Nothing is remembered: the next time the reader looks they are asked again, unless a sync has decided it. */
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
