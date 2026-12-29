import {HttpTestingController} from '@angular/common/http/testing';
import {TestBed} from '@angular/core/testing';
import {QueryClient} from '@tanstack/angular-query';
import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest';

import {API_CONFIG} from '../../../core/config/api-config';
import {createAuthServiceStub, createQueryClientHarness, flushQueryAsync} from '../../../core/testing/query-testing';
import {getTranslocoModule} from '../../../core/testing/transloco-testing';
import {AuthService} from '../../../shared/service/auth.service';
import {bookQueryKeys} from '../../book/data/book-query-keys';
import {readingQueryKeys} from '../../reading/data/reading-query-keys';
import {UserService} from '../../settings/user-management/user.service';
import {moonSyncCommandKeys} from '../data/moon-sync-command-keys';
import type {MoonReaderPlace, MoonReaderSync, MoonSyncHistoryEntry, ReaderPlace} from '../data/moon-sync.models';
import {MoonReaderService} from './moon-reader.service';

const URL = `${API_CONFIG.BASE_URL}/api/v1/moon-sync/books/3/files/30/reader`;
const FILE = {bookId: 3, bookFileId: 30};
const OPENING = {cfi: 'epubcfi(/6/4!/4/2)', page: null, percentage: 12};
const PLACE: MoonReaderPlace = {
  ask: true, moonPlace: '15@0#24956', cfi: 'epubcfi(/6/8!/4/6)', page: null, percent: 34.2, chapter: 'Cyclops', readAt: '2026-12-25T10:00:00Z', skipped: null,
  grimmoryPercent: 12, sentToMoon: true, pagesSentToMoon: true, dryRun: false,
};
const APPLIED: MoonSyncHistoryEntry = {
  id: 7, createdAt: '2026-12-25T10:00:00Z', bookId: 3, bookTitle: 'Ulysses', bookFileId: 30, fileName: 'Ulysses.epub', direction: 'TO_GRIMMORY',
  kind: 'PROGRESS', result: 'APPLIED', note: null, problem: null, moonFileName: 'Ulysses.epub', moonPlace: PLACE.moonPlace, grimmoryPercent: 12,
  incomingPercent: 34.2, highlights: null, dryRun: false,
};
const HIGHLIGHTS: MoonSyncHistoryEntry = {
  ...APPLIED, kind: 'HIGHLIGHTS', highlights: {added: 1, changed: 0, replaced: 0, deleted: 0, kept: 0, paired: 0, leftOut: 0, examples: []},
};

describe('MoonReaderService', () => {
  let reader: MoonReaderService;
  let http: HttpTestingController;
  let client: QueryClient;
  let opened: ReaderPlace | null | undefined;
  let late: ReaderPlace[];
  const saving = {hold: vi.fn(), holdOpenedOnly: vi.fn(() => true), release: vi.fn()};

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [getTranslocoModule({preloadLangs: true})],
      providers: [
        ...createQueryClientHarness().providers,
        {provide: AuthService, useValue: createAuthServiceStub()},
        {provide: UserService, useValue: {}},
        MoonReaderService,
      ],
    });
    reader = TestBed.inject(MoonReaderService);
    http = TestBed.inject(HttpTestingController);
    client = TestBed.inject(QueryClient);
    client.setQueryData(bookQueryKeys.detail(3, true), {});
    opened = undefined;
    late = [];
    reader.lateJumps$.subscribe(place => late.push(place));
  });

  afterEach(() => {
    vi.clearAllMocks();
    http.verify();
    TestBed.resetTestingModule();
  });

  /** The reader is ready to go to a place, unless it still waits for one. */
  async function look(sync: MoonReaderSync = {synced: true, waitSeconds: 30, highlights: false}): Promise<void> {
    reader.look(FILE, OPENING, saving);
    void reader.placeToOpen().then(place => opened = place);
    await flushQueryAsync(2);
    http.expectOne(URL).flush(sync);
    await flushQueryAsync(2);
  }

  async function answer(path: 'open' | 'jump' | 'stay' | 'highlights', body: MoonReaderPlace | MoonSyncHistoryEntry[] | null): Promise<void> {
    http.expectOne(request => request.method === 'POST' && request.url === `${URL}/${path}`).flush(body);
    await flushQueryAsync(2);
  }

  async function lookTooLong(): Promise<void> {
    await look({synced: true, waitSeconds: 0.01, highlights: false});
    await vi.waitFor(() => expect(opened).toBeNull());
  }

  const bookIsStale = () => client.getQueryState(bookQueryKeys.detail(3, true))?.isInvalidated;

  it('tells the reader of new highlights, and doesn\'t wait for them', async () => {
    const changed = vi.fn();
    reader.highlightsChanged$.subscribe(changed);
    client.setQueryData(readingQueryKeys.annotations(3), []);
    await look({synced: false, waitSeconds: 30, highlights: true});
    expect(opened).toBeNull();
    expect(changed).not.toHaveBeenCalled();

    await answer('highlights', [HIGHLIGHTS]);

    expect(changed).toHaveBeenCalledOnce();
    expect(client.getQueryState(readingQueryKeys.annotations(3))?.isInvalidated).toBe(true);
    expect(bookIsStale()).toBeFalsy();
  });

  it.each<[string, MoonSyncHistoryEntry[]]>([
    ['nothing is new', []],
    ['it was a dry run', [{...HIGHLIGHTS, dryRun: true}]],
    ['some were only left out', [{...HIGHLIGHTS, result: 'UNRESOLVABLE'}]],
    ['some were only sent to Moon+', [{...HIGHLIGHTS, direction: 'TO_MOON'}]],
  ])('leaves the reader\'s highlights alone when %s', async (_, entries) => {
    const changed = vi.fn();
    reader.highlightsChanged$.subscribe(changed);
    await look({synced: true, waitSeconds: 30, highlights: true});
    await answer('open', null);
    await answer('highlights', entries);

    expect(changed).not.toHaveBeenCalled();
  });

  it('opens the book as ever when highlights can\'t be brought over', async () => {
    await look({synced: false, waitSeconds: 30, highlights: true});
    http.expectOne(`${URL}/highlights`).flush(null, {status: 500, statusText: 'Broken'});
    await flushQueryAsync(2);

    expect(opened).toBeNull();
  });

  it('opens the reader\'s own place when nobody looked', async () => {
    expect(await reader.placeToOpen()).toBeNull();
  });

  it('asks nothing of Moon+ when the file isn\'t synced', async () => {
    await look({synced: false, waitSeconds: 30, highlights: false});

    expect(opened).toBeNull();
  });

  it('opens the reader\'s own place when it can\'t find out whether to ask', async () => {
    reader.look(FILE, OPENING, saving);
    void reader.placeToOpen().then(place => opened = place);
    await flushQueryAsync(2);
    http.expectOne(URL).flush(null, {status: 500, statusText: 'Broken'});
    await flushQueryAsync(2);

    expect(opened).toBeNull();
  });

  it('says where the reader opens the book, and waits', async () => {
    await look();

    const request = http.expectOne(`${URL}/open`);
    expect(request.request.body).toEqual(OPENING);
    expect(opened).toBeUndefined();
    request.flush(null);
    await flushQueryAsync(2);
    expect(opened).toBeNull();
    expect(reader.offer()).toBeNull();
  });

  it('opens the reader\'s own place when looking fails', async () => {
    await look();
    http.expectOne(`${URL}/open`).flush(null, {status: 500, statusText: 'Broken'});
    await flushQueryAsync(2);

    expect(opened).toBeNull();
  });

  it('goes to a place that was taken over without asking', async () => {
    await look();
    await answer('open', {...PLACE, ask: false});

    expect(opened).toMatchObject({cfi: PLACE.cfi, percent: 34.2});
    expect(reader.offer()).toBeNull();
    expect(bookIsStale()).toBe(true);
  });

  it('waits for an answer, however long that takes', async () => {
    await look({synced: true, waitSeconds: 0.05, highlights: false});
    await answer('open', PLACE);
    await new Promise(resolve => setTimeout(resolve, 80));

    expect(reader.offer()).toEqual(PLACE);
    expect(opened).toBeUndefined();
    expect(bookIsStale()).toBe(false);
  });

  it('jumps to the place it showed once Grimmory has taken that over', async () => {
    await look();
    await answer('open', PLACE);

    void reader.jump(null);
    await flushQueryAsync(2);
    expect(reader.isJumping()).toBe(true);
    reader.decideLater();
    expect(reader.offer(), 'too late to decide otherwise').not.toBeNull();
    const request = http.expectOne(candidate => candidate.url === `${URL}/jump`);
    expect(request.request.params.get('moonPlace')).toBe(PLACE.moonPlace);
    request.flush([APPLIED]);
    await flushQueryAsync(2);

    expect(opened).toMatchObject({cfi: PLACE.cfi, percent: 34.2});
    expect(reader.offer()).toBeNull();
    expect(bookIsStale()).toBe(true);
  });

  it('jumps also when the request fails', async () => {
    await look();
    await answer('open', PLACE);

    void reader.jump(null);
    await flushQueryAsync(2);
    http.expectOne(candidate => candidate.url === `${URL}/jump`).flush(null, {status: 500, statusText: 'Broken'});
    await flushQueryAsync(2);

    expect(opened).toMatchObject({cfi: PLACE.cfi});
  });

  it('asks about the place where Moon+ is by now when the question was settled outside the reader', async () => {
    const now = {...PLACE, moonPlace: '18@0#1200', cfi: 'epubcfi(/6/12!/4/2)', percent: 50};
    await look();
    await answer('open', PLACE);

    void reader.jump(null);
    await flushQueryAsync(2);
    await answer('jump', []);
    expect(reader.isJumping()).toBe(true);
    await answer('open', now);
    expect(opened, 'not to the old place').toBeUndefined();
    expect(reader.offer()).toEqual(now);

    void reader.jump(null);
    await flushQueryAsync(2);
    await answer('jump', [APPLIED]);
    expect(opened).toMatchObject({cfi: now.cfi});
  });

  it.each([
    ['there is nothing new', null],
    ['Moon+ is still there', PLACE],
  ])('jumps to the place it showed when the question was settled and %s', async (_, now) => {
    await look();
    await answer('open', PLACE);

    void reader.jump(null);
    await flushQueryAsync(2);
    await answer('jump', []);
    await answer('open', now);

    expect(opened).toMatchObject({cfi: PLACE.cfi});
    expect(reader.offer()).toBeNull();
  });

  it('jumps to the place it showed when that takes too long', async () => {
    await look();
    await answer('open', PLACE);
    vi.useFakeTimers();
    try {
      void reader.jump(null);
      await vi.advanceTimersByTimeAsync(4900);
      expect(opened).toBeUndefined();
      await vi.advanceTimersByTimeAsync(200);
    } finally {
      vi.useRealTimers();
    }

    expect(opened).toMatchObject({cfi: PLACE.cfi});
    expect(reader.offer()).toBeNull();
    await answer('jump', [APPLIED]);
  });

  it('stays without waiting for Moon+', async () => {
    await look();
    await answer('open', PLACE);

    reader.stay();
    await flushQueryAsync(2);

    expect(opened).toBeNull();
    expect(reader.offer()).toBeNull();
    const request = http.expectOne(candidate => candidate.url === `${URL}/stay`);
    expect(request.request.params.get('moonPlace')).toBe(PLACE.moonPlace);
    request.flush([{...APPLIED, result: 'UNDONE'}]);
    await flushQueryAsync(2);
    expect(bookIsStale(), 'can be back from Moon+\'s place').toBe(true);
  });

  it('fails when Moon+ couldn\'t be told, so that someone hears of it', async () => {
    await look();
    await answer('open', PLACE);

    reader.stay();
    await flushQueryAsync(2);
    await answer('stay', [{...APPLIED, result: 'KEPT'}, {...APPLIED, direction: 'TO_MOON', result: 'FAILED'}]);

    const [stay] = client.getMutationCache().findAll({mutationKey: moonSyncCommandKeys.stay()});
    expect(stay.state.error?.message).toBe('Couldn\'t sync with Moon+.');
    expect(stay.meta, 'shown as any error').toBeUndefined();
  });

  it('stays for now, and tells nobody, when someone doesn\'t decide', async () => {
    await look();
    await answer('open', PLACE);

    reader.decideLater();
    await flushQueryAsync(2);

    expect(opened).toBeNull();
    expect(reader.offer()).toBeNull();
  });

  it('stays in a dry run also when someone jumps', async () => {
    await look();
    await answer('open', {...PLACE, dryRun: true});

    void reader.jump(null);
    await flushQueryAsync(2);
    await answer('jump', [{...APPLIED, dryRun: true}]);

    expect(opened).toBeNull();
    expect(bookIsStale()).toBe(false);
  });

  it('asks later when Moon+ takes too long, and jumps then', async () => {
    await lookTooLong();
    expect(reader.offer()).toBeNull();

    await answer('open', PLACE);
    expect(reader.offer(), 'the book has no page to leave yet').toBeNull();
    void reader.opened();
    await flushQueryAsync(2);
    expect(reader.offer()).toEqual(PLACE);
    void reader.jump(null);
    await flushQueryAsync(2);
    await answer('jump', [APPLIED]);

    expect(late).toMatchObject([{cfi: PLACE.cfi, percent: 34.2}]);
  });

  it('says where the reader is by now when it looks again', async () => {
    const current = {cfi: 'epubcfi(/6/6!/4,/2/1:0,/8/1:40)', page: null, percentage: 20};
    await lookTooLong();
    void reader.opened();
    await answer('open', PLACE);

    void reader.jump(current);
    await flushQueryAsync(2);
    await answer('jump', []);

    const request = http.expectOne(`${URL}/open`);
    expect(request.request.body).toEqual(current);
    request.flush({...PLACE, moonPlace: '18@0#1200'});
    await flushQueryAsync(2);
    expect(late).toEqual([]);
    expect(reader.offer()?.moonPlace).toBe('18@0#1200');
  });

  it('doesn\'t wait for a server that doesn\'t answer', async () => {
    vi.useFakeTimers();
    try {
      reader.look(FILE, OPENING, saving);
      void reader.placeToOpen().then(place => opened = place);
      await vi.advanceTimersByTimeAsync(2900);
      expect(opened).toBeUndefined();
      await vi.advanceTimersByTimeAsync(200);
      expect(opened).toBeNull();
    } finally {
      vi.useRealTimers();
    }
    http.expectOne(URL).flush({synced: false, waitSeconds: 30, highlights: false});
  });

  it('doesn\'t move someone who stays, or reads on already, once the book is open', async () => {
    await lookTooLong();
    void reader.opened();
    await answer('open', PLACE);
    reader.stay();
    await flushQueryAsync(2);
    await answer('stay', []);
    expect(late).toEqual([]);

    saving.holdOpenedOnly.mockReturnValueOnce(false);
    await lookTooLong();
    void reader.opened();
    await answer('open', {...PLACE, ask: false});
    expect(reader.offer()).toBeNull();
    expect(late).toEqual([]);
  });

  it('opens the book first when it never waits, also when Moon+ was quicker', async () => {
    reader.look(FILE, OPENING, saving);
    await flushQueryAsync(2);
    http.expectOne(URL).flush({synced: true, waitSeconds: 0, highlights: false});
    await flushQueryAsync(2);
    await answer('open', PLACE);

    expect(await reader.placeToOpen()).toBeNull();
    expect(reader.offer()).toBeNull();
    void reader.opened();
    await flushQueryAsync(2);
    expect(reader.offer()).toEqual(PLACE);
  });

  describe('saving pages', () => {
    it('goes on as always when Moon+ answers in time', async () => {
      await look();
      await answer('open', null);
      await reader.opened();

      expect(saving.hold).not.toHaveBeenCalled();
      expect(saving.release).not.toHaveBeenCalled();
    });

    it('waits for Moon+\'s place, and saves the page when there is nothing new', async () => {
      await lookTooLong();
      expect(saving.hold).toHaveBeenCalledOnce();
      void reader.opened();
      await flushQueryAsync(2);
      expect(saving.holdOpenedOnly).not.toHaveBeenCalled();

      await answer('open', null);

      expect(saving.release).toHaveBeenCalledExactlyOnceWith({saveShown: true});
    });

    it('goes to a place nearby that was taken over, and doesn\'t save the page that was opened over it', async () => {
      await lookTooLong();
      void reader.opened();
      await answer('open', {...PLACE, ask: false});

      expect(saving.release).toHaveBeenCalledExactlyOnceWith({saveShown: false});
      expect(late).toMatchObject([{cfi: PLACE.cfi}]);
    });

    it('saves pages that were turned to once it asks, and not the one it jumps from', async () => {
      await lookTooLong();
      void reader.opened();
      await answer('open', PLACE);
      expect(saving.holdOpenedOnly).toHaveBeenCalledOnce();
      expect(saving.release).not.toHaveBeenCalled();

      void reader.jump(null);
      await flushQueryAsync(2);
      await answer('jump', [APPLIED]);

      expect(saving.release).toHaveBeenCalledExactlyOnceWith({saveShown: false});
    });

    it('saves the page once Moon+ was told to stay', async () => {
      await lookTooLong();
      void reader.opened();
      await answer('open', PLACE);
      reader.stay();
      await flushQueryAsync(2);
      expect(saving.release).not.toHaveBeenCalled();

      await answer('stay', []);

      expect(saving.release).toHaveBeenCalledExactlyOnceWith({saveShown: true});
    });

    it('saves the page when someone doesn\'t decide', async () => {
      await lookTooLong();
      void reader.opened();
      await answer('open', PLACE);
      reader.decideLater();
      await flushQueryAsync(2);

      expect(saving.release).toHaveBeenCalledExactlyOnceWith({saveShown: true});
    });

    it('goes to a place nearby also when the book took long to open', async () => {
      await lookTooLong();
      await answer('open', {...PLACE, ask: false});
      vi.useFakeTimers({now: Date.now() + 60_000, toFake: ['Date']});
      await reader.opened();
      vi.useRealTimers();

      expect(late).toMatchObject([{cfi: PLACE.cfi}]);
    });

    it('says that staying is sent once a page was turned', async () => {
      saving.holdOpenedOnly.mockReturnValueOnce(false);
      await lookTooLong();
      void reader.opened();
      await answer('open', {...PLACE, sentToMoon: false});

      expect(reader.offer()?.sentToMoon).toBe(true);
    });

    it('doesn\'t hold back pages for long, nor move the page then', async () => {
      vi.useFakeTimers();
      try {
        reader.look(FILE, OPENING, saving);
        void reader.placeToOpen();
        await vi.advanceTimersByTimeAsync(3100);
        expect(saving.hold).toHaveBeenCalledOnce();
        void reader.opened();
        await vi.advanceTimersByTimeAsync(9800);
        expect(saving.holdOpenedOnly).not.toHaveBeenCalled();
        await vi.advanceTimersByTimeAsync(200);
        expect(saving.holdOpenedOnly).toHaveBeenCalledOnce();
      } finally {
        // Not back to the real time yet: that is what the reader measures.
        vi.useFakeTimers({now: Date.now(), toFake: ['Date']});
      }
      http.expectOne(URL).flush({synced: true, waitSeconds: 3, highlights: false});
      await flushQueryAsync(2);
      await answer('open', {...PLACE, ask: false});
      vi.useRealTimers();

      expect(saving.release).not.toHaveBeenCalled();
      expect(late).toEqual([]);
    });
  });
});
