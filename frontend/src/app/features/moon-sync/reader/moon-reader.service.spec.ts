import {HttpTestingController} from '@angular/common/http/testing';
import {TestBed} from '@angular/core/testing';
import {QueryClient} from '@tanstack/angular-query';
import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest';

import {API_CONFIG} from '../../../core/config/api-config';
import {createAuthServiceStub, createQueryClientHarness, flushQueryAsync} from '../../../core/testing/query-testing';
import {getTranslocoModule} from '../../../core/testing/transloco-testing';
import {AuthService} from '../../../shared/service/auth.service';
import {bookQueryKeys} from '../../book/data/book-query-keys';
import {UserService} from '../../settings/user-management/user.service';
import {moonSyncCommandKeys} from '../data/moon-sync-command-keys';
import type {MoonJump, ReaderPlace, MoonReaderPlace, MoonReaderSync, MoonSyncHistoryEntry} from '../data/moon-sync.models';
import {MoonReaderService} from './moon-reader.service';

const URL = `${API_CONFIG.BASE_URL}/api/v1/moon-sync/books/3/files/30/reader`;
const FILE = {bookId: 3, bookFileId: 30};
const OPENING = {cfi: 'epubcfi(/6/4!/4/2)', percentage: 12};
const PLACE: MoonReaderPlace = {
  ask: true, moonPlace: '15@0#24956', cfi: 'epubcfi(/6/8!/4/6)', percent: 34.2, chapter: 'Cyclops', readAt: '2026-12-25T10:00:00Z', skipped: null,
  sentToMoon: true, dryRun: false,
};
const APPLIED: MoonSyncHistoryEntry = {
  id: 7, createdAt: '2026-12-25T10:00:00Z', bookId: 3, bookTitle: 'Ulysses', bookFileId: 30, fileName: 'Ulysses.epub', direction: 'TO_GRIMMORY',
  kind: 'PROGRESS', result: 'APPLIED', note: null, problem: null, moonFileName: 'Ulysses.epub', moonPlace: PLACE.moonPlace, grimmoryPercent: 12,
  incomingPercent: 34.2, dryRun: false,
};

describe('MoonReaderService', () => {
  let reader: MoonReaderService;
  let http: HttpTestingController;
  let client: QueryClient;
  let opened: ReaderPlace | null | undefined;
  let late: ReaderPlace[];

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
    http.verify();
    TestBed.resetTestingModule();
  });

  /** The reader is ready to go to a place, unless it still waits for one. */
  async function look(sync: MoonReaderSync = {synced: true, waitSeconds: 30}): Promise<void> {
    reader.look(FILE, OPENING);
    void reader.placeToOpen().then(place => opened = place);
    await flushQueryAsync(2);
    http.expectOne(URL).flush(sync);
    await flushQueryAsync(2);
  }

  async function answer(path: 'open' | 'jump' | 'stay', body: MoonReaderPlace | MoonJump | MoonSyncHistoryEntry[] | null): Promise<void> {
    http.expectOne(request => request.method === 'POST' && request.url === `${URL}/${path}`).flush(body);
    await flushQueryAsync(2);
  }

  async function lookTooLong(): Promise<void> {
    await look({synced: true, waitSeconds: 0.01});
    await vi.waitFor(() => expect(opened).toBeNull());
  }

  const bookIsStale = () => client.getQueryState(bookQueryKeys.detail(3, true))?.isInvalidated;

  it('opens the reader\'s own place when nobody looked', async () => {
    expect(await reader.placeToOpen()).toBeNull();
  });

  it('asks nothing of Moon+ when the file isn\'t synced', async () => {
    await look({synced: false, waitSeconds: 30});

    expect(opened).toBeNull();
  });

  it('opens the reader\'s own place when it can\'t find out whether to ask', async () => {
    reader.look(FILE, OPENING);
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
    await look({synced: true, waitSeconds: 0.05});
    await answer('open', PLACE);
    await new Promise(resolve => setTimeout(resolve, 80));

    expect(reader.offer()).toEqual(PLACE);
    expect(opened).toBeUndefined();
    expect(bookIsStale()).toBe(false);
  });

  it('jumps to where Grimmory is after it took over Moon+\'s place', async () => {
    await look();
    await answer('open', PLACE);

    void reader.jump();
    await flushQueryAsync(2);
    expect(reader.isJumping()).toBe(true);
    reader.decideLater();
    expect(reader.offer(), 'too late to decide otherwise').not.toBeNull();
    const request = http.expectOne(candidate => candidate.url === `${URL}/jump`);
    expect(request.request.params.get('moonPlace')).toBe(PLACE.moonPlace);
    request.flush({entries: [APPLIED], place: {cfi: 'epubcfi(/6/10!/4/2)', percent: 40}});
    await flushQueryAsync(2);

    expect(opened).toEqual({cfi: 'epubcfi(/6/10!/4/2)', percent: 40});
    expect(reader.offer()).toBeNull();
    expect(bookIsStale()).toBe(true);
  });

  it.each([
    ['Grimmory is there already', {entries: [], place: null}, 200],
    ['the request fails', null, 500],
  ])('jumps to the place it showed when %s', async (_when, body, status) => {
    await look();
    await answer('open', PLACE);

    void reader.jump();
    await flushQueryAsync(2);
    http.expectOne(candidate => candidate.url === `${URL}/jump`).flush(body, {status, statusText: 'Answered'});
    await flushQueryAsync(2);

    expect(opened).toMatchObject({cfi: PLACE.cfi});
  });

  it('jumps to the place it showed when that takes too long', async () => {
    await look();
    await answer('open', PLACE);
    vi.useFakeTimers();
    try {
      void reader.jump();
      await vi.advanceTimersByTimeAsync(4900);
      expect(opened).toBeUndefined();
      await vi.advanceTimersByTimeAsync(200);
    } finally {
      vi.useRealTimers();
    }

    expect(opened).toMatchObject({cfi: PLACE.cfi});
    expect(reader.offer()).toBeNull();
    await answer('jump', {entries: [APPLIED], place: null});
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

    void reader.jump();
    await flushQueryAsync(2);
    await answer('jump', {entries: [{...APPLIED, dryRun: true}], place: null});

    expect(opened).toBeNull();
    expect(bookIsStale()).toBe(false);
  });

  it('asks later when Moon+ takes too long, and jumps then', async () => {
    await lookTooLong();
    expect(reader.offer()).toBeNull();

    await answer('open', PLACE);
    expect(reader.offer()).toEqual(PLACE);
    void reader.jump();
    await flushQueryAsync(2);
    await answer('jump', {entries: [APPLIED], place: {cfi: PLACE.cfi, percent: 34.2}});

    expect(late).toEqual([{cfi: PLACE.cfi, percent: 34.2}]);
  });

  it('doesn\'t move someone who stays, or a place nearby, once the book is open', async () => {
    await lookTooLong();
    await answer('open', PLACE);
    reader.stay();
    await flushQueryAsync(2);
    await answer('stay', []);
    expect(late).toEqual([]);

    await lookTooLong();
    await answer('open', {...PLACE, ask: false});
    expect(reader.offer()).toBeNull();
    expect(late).toEqual([]);
  });
});
