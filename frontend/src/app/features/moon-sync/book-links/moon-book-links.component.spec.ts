import {HttpTestingController} from '@angular/common/http/testing';
import {type ComponentFixture, TestBed} from '@angular/core/testing';
import {provideRouter} from '@angular/router';
import {type Confirmation, ConfirmationService} from '@openng/optimus-ui/api';
import {QueryClient} from '@tanstack/angular-query';
import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest';

import {API_CONFIG} from '../../../core/config/api-config';
import {createAuthServiceStub, createQueryClientHarness, flushQueryAsync} from '../../../core/testing/query-testing';
import {getTranslocoModule} from '../../../core/testing/transloco-testing';
import {AuthService} from '../../../shared/service/auth.service';
import {bookQueryKeys} from '../../book/data/book-query-keys';
import {bookDetailQueryKey, BOOKS_QUERY_KEY} from '../../book/service/book-query-keys';
import {UserService} from '../../settings/user-management/user.service';
import {moonSyncQueryKeys} from '../data/moon-sync-query-keys';
import type {MoonBookLink, MoonDeletedHighlights, MoonSyncChoices, MoonSyncHistoryEntry} from '../data/moon-sync.models';
import {MoonBookLinksComponent} from './moon-book-links.component';

const URL = `${API_CONFIG.BASE_URL}/api/v1/moon-sync/books/3`;
const LINKED: MoonBookLink = {
  bookId: 3, bookTitle: 'Dune', bookFileId: 30, fileName: 'Dune.epub', state: 'LINKED', moonFileName: 'Dune_12.epub',
  matchedAt: '2026-12-23T10:00:00Z', synced: true, outdatedHighlights: 0,
};
const NOT_LINKED: MoonBookLink = {
  ...LINKED, bookFileId: 31, fileName: 'Dune.pdf', state: 'NOT_LINKED', moonFileName: null, matchedAt: null, synced: false,
};
const APPLIED: MoonSyncHistoryEntry = {
  id: 1, createdAt: '2026-12-24T10:00:00Z', bookId: 3, bookTitle: 'Dune', bookFileId: 30, fileName: 'Dune.epub', direction: 'TO_GRIMMORY',
  kind: 'PROGRESS', result: 'APPLIED', note: null, problem: null, moonFileName: 'Dune_12.epub', moonPlace: '3@0#12', grimmoryPercent: 12,
  incomingPercent: 33.8, highlights: null, dryRun: false,
};

describe('MoonBookLinksComponent', () => {
  let fixture: ComponentFixture<MoonBookLinksComponent>;
  let http: HttpTestingController;
  let client: QueryClient;
  let choices: MoonSyncChoices;
  let deleted: MoonDeletedHighlights['highlights'];
  let admin: boolean;
  const confirm = vi.fn<(confirmation: Confirmation) => void>();

  beforeEach(() => {
    admin = false;
    choices = {skipped: [], undoable: []};
    deleted = [];
    confirm.mockReset();
    TestBed.configureTestingModule({
      imports: [MoonBookLinksComponent, getTranslocoModule()],
      providers: [
        ...createQueryClientHarness().providers,
        provideRouter([]),
        {provide: AuthService, useValue: createAuthServiceStub()},
        {provide: UserService, useValue: {currentUser: () => ({permissions: {admin}})}},
        {provide: ConfirmationService, useValue: {confirm}},
      ],
    });
    http = TestBed.inject(HttpTestingController);
    client = TestBed.inject(QueryClient);
    client.setQueryData(bookQueryKeys.detail(3, true), {});
    client.setQueryData(bookDetailQueryKey(3, true), {});
    client.setQueryData(BOOKS_QUERY_KEY, []);
  });

  afterEach(() => {
    http.verify();
    TestBed.resetTestingModule();
  });

  async function show(...links: readonly MoonBookLink[]): Promise<void> {
    fixture = TestBed.createComponent(MoonBookLinksComponent);
    fixture.componentRef.setInput('bookId', 3);
    await flushQueryAsync(2);
    http.expectOne(`${URL}/links`).flush(links);
    await flushQueryAsync(2);
    await answerChoices();
  }

  async function answerChoices(): Promise<void> {
    http.match(`${URL}/choices`).forEach(request => request.flush(choices));
    http.match(`${URL}/deleted-highlights`).forEach(request => request.flush({restorable: true, highlights: deleted}));
    await flushQueryAsync(2);
  }

  async function answerPull(...entries: readonly MoonSyncHistoryEntry[]): Promise<void> {
    http.expectOne({method: 'POST', url: `${URL}/pull`}).flush(entries);
    await flushQueryAsync(2);
    await answerChoices();
  }

  async function syncNow(...entries: readonly MoonSyncHistoryEntry[]): Promise<void> {
    button('Sync now')!.click();
    await flushQueryAsync(2);
    http.expectOne({method: 'POST', url: `${URL}/sync`}).flush(entries);
    await flushQueryAsync(2);
    await answerChoices();
  }

  const element = () => fixture.nativeElement as HTMLElement;
  const textOf = (part: Element | null | undefined) => part?.textContent.replace(/\s+/g, ' ').trim();
  const links = () => [...element().querySelectorAll('li')].map(item => [...item.children].map(textOf).join(' '));
  const outcome = () => textOf(element().querySelector('[role=status]'));
  const button = (label: string) => [...element().querySelectorAll('button')].find(candidate => textOf(candidate) === label);
  /** In every cache of books: the book's page and the series page still read the old ones. */
  const booksAreStale = () => [bookQueryKeys.detail(3, true), bookDetailQueryKey(3, true), BOOKS_QUERY_KEY]
    .map(queryKey => client.getQueryState(queryKey)?.isInvalidated);

  it('lists highlights that sync has just deleted', async () => {
    await show(LINKED);
    expect(textOf(element())).not.toContain('Recently deleted');
    deleted = [{
      id: 7, direction: 'TO_GRIMMORY', text: 'I must not fear.', color: null, style: null, note: null, chapterTitle: null, deletedAt: '2026-12-24T10:00:00Z',
      keptUntil: '2027-01-23T10:00:00Z',
    }];
    await answerPull({
      ...APPLIED, kind: 'HIGHLIGHTS', highlights: {added: 0, changed: 0, replaced: 0, deleted: 1, kept: 0, paired: 0, leftOut: 0, examples: []},
    });

    expect(outcome()).toContain('Highlights from Moon+: 1 deleted.');
    expect(textOf(element())).toContain('Recently deleted by sync (1)');
  });

  it('still lists deleted highlights while sync is off', async () => {
    deleted = [{
      id: 7, direction: 'TO_GRIMMORY', text: 'I must not fear.', color: null, style: null, note: null, chapterTitle: null, deletedAt: '2026-12-24T10:00:00Z',
      keptUntil: '2027-01-23T10:00:00Z',
    }];
    await show();

    expect(textOf(element())).toBe('Recently deleted by sync (1)');
  });

  it('names the format when the book has several files', async () => {
    await show(LINKED, NOT_LINKED);
    await answerPull();

    expect(links()).toEqual(['Moon+ (EPUB): Linked Dune_12.epub', 'Moon+ (PDF): Not linked']);
  });

  it('says which file was synced when the book has several', async () => {
    await show(LINKED, {...LINKED, bookFileId: 31, fileName: 'Dune (illustrated).epub'});
    await answerPull(APPLIED, {...APPLIED, id: 2, fileName: 'Dune (illustrated).epub', result: 'GRIMMORY_NEWER'});

    expect(outcome()).toMatch(/^Dune\.epub ?Took over .* Dune \(illustrated\)\.epub ?Kept /);
  });

  it('shows nothing when sync is off or not the user\'s', async () => {
    await show();

    expect(textOf(element())).toBe('');
  });

  it('takes over Moon+\'s position when the book is opened, and shows it', async () => {
    await show(LINKED);
    await answerPull(APPLIED);

    expect(outcome()).toBe('Took over Moon+\'s position, 33.8%. Grimmory was at 12%.');
    expect(booksAreStale()).toEqual([true, true, true]);
  });

  it('stays quiet when there is nothing new, unless asked', async () => {
    await show(LINKED);
    await answerPull();
    expect(outcome()).toBe('');

    await syncNow();

    expect(outcome()).toBe('Nothing new to sync.');
    expect(booksAreStale()).toEqual([false, false, false]);
  });

  it('sends Grimmory\'s position when asked, and leaves the book as it is', async () => {
    await show(LINKED);
    await answerPull();

    await syncNow({...APPLIED, direction: 'TO_MOON', grimmoryPercent: 41.2, incomingPercent: 40.9});

    expect(outcome()).toBe('Sent Grimmory\'s position to Moon+, 41.2%.');
    expect(booksAreStale()).toEqual([false, false, false]);
    http.expectOne(`${URL}/links`).flush([LINKED]);
  });

  it('shows the link anew when Moon+\'s file was only just made', async () => {
    await show({...LINKED, state: 'MOON_FILE_MISSING'});
    await answerPull();
    expect(links()).toEqual(['Moon+: Moon+ file missing Dune_12.epub']);

    await syncNow({...APPLIED, direction: 'TO_MOON', grimmoryPercent: 41.2, incomingPercent: 40.9});
    http.expectOne(`${URL}/links`).flush([LINKED]);
    await flushQueryAsync(2);

    expect(links()).toEqual(['Moon+: Linked Dune_12.epub']);
  });

  it('pulls once per opened book, also when the links are read again', async () => {
    await show(LINKED);
    await answerPull();

    client.setQueryData(moonSyncQueryKeys.bookLinks(3), [{...LINKED, matchedAt: '2026-12-24T10:00:00Z'}]);
    await flushQueryAsync(2);

    expect(http.match({method: 'POST', url: `${URL}/pull`})).toEqual([]);
  });

  it('says what a dry run would do and leaves the book as it is', async () => {
    await show(LINKED);
    await answerPull({...APPLIED, dryRun: true});

    expect(outcome()).toBe('Dry run Would take over Moon+\'s position, 33.8%. Grimmory was at 12%.');
    expect(booksAreStale()).toEqual([false, false, false]);
  });

  it.each<[string, MoonBookLink]>([
    ['progress of its format isn\'t synced', {...LINKED, synced: false}],
    ['the linked user can\'t open it', {...LINKED, state: 'NO_ACCESS'}],
  ])('doesn\'t pull while %s', async (_reason, link) => {
    await show(link);

    http.expectNone({method: 'POST', url: `${URL}/pull`});
    expect(button('Sync now')).toBeUndefined();
  });

  it('looks for a book that isn\'t linked, and shows the link once there is one', async () => {
    await show({...NOT_LINKED, synced: true});
    expect(links()).toEqual(['Moon+: Not linked']);
    expect(button('Sync now')).toBeUndefined();

    await answerPull(APPLIED);
    http.expectOne(`${URL}/links`).flush([LINKED]);
    await flushQueryAsync(2);
    await answerChoices();

    expect(links()).toEqual(['Moon+: Linked Dune_12.epub']);
    expect(outcome()).toBe('Took over Moon+\'s position, 33.8%. Grimmory was at 12%.');
    http.expectNone({method: 'POST', url: `${URL}/pull`});
  });

  it('shows the link anew when the book turned out to have another name on the phone', async () => {
    await show(LINKED);
    await answerPull({...APPLIED, result: 'GRIMMORY_NEWER', moonFileName: 'Dune - Frank Herbert.epub'});
    http.expectOne(`${URL}/links`).flush([{...LINKED, moonFileName: 'Dune - Frank Herbert.epub'}]);
    await flushQueryAsync(2);
    await answerChoices();

    expect(links()).toEqual(['Moon+: Linked Dune - Frank Herbert.epub']);
  });

  it('says when a pull fails', async () => {
    await show(LINKED);
    http.expectOne({method: 'POST', url: `${URL}/pull`}).flush(null, {status: 500, statusText: 'Server Error'});
    await flushQueryAsync(2);

    expect(textOf(element().querySelector('app-message'))).toBe('Couldn\'t sync with Moon+.');
  });

  it('offers to undo the last sync, and asks first', async () => {
    choices = {skipped: [], undoable: [APPLIED]};
    await show(LINKED);
    await answerPull(APPLIED);
    expect(textOf(element().querySelector('app-moon-undo'))).toMatch(/^Taken over from Moon\+ on 12\/24\/26, 10:00.AM: 33\.8%\. ?Undo: back to 12%$/);

    button('Undo: back to 12%')!.click();
    http.expectNone(`${URL}/history/1/undo`);
    expect(confirm.mock.lastCall![0].message).toMatch(/^Grimmory goes back to 12%, /);
    confirm.mock.lastCall![0].accept!();
    await flushQueryAsync(2);
    client.setQueryData(BOOKS_QUERY_KEY, []);
    choices = {skipped: [], undoable: []};
    http.expectOne({method: 'POST', url: `${URL}/history/1/undo`})
      .flush([{...APPLIED, id: 2, result: 'UNDONE', grimmoryPercent: 33.8, incomingPercent: 12}]);
    await flushQueryAsync(2);
    await answerChoices();

    expect(textOf(element().querySelector('app-moon-undo'))).toBe('Undid the last sync: Grimmory went back from 33.8% to 12%.');
    expect(outcome()).toBe('');
    expect(booksAreStale()).toEqual([true, true, true]);
  });

  it('says when an undo fails, and offers it again', async () => {
    choices = {skipped: [], undoable: [APPLIED]};
    await show(LINKED);
    await answerPull();
    button('Undo: back to 12%')!.click();
    confirm.mock.lastCall![0].accept!();
    await flushQueryAsync(2);
    http.expectOne({method: 'POST', url: `${URL}/history/1/undo`}).flush(null, {status: 500, statusText: 'Server Error'});
    await flushQueryAsync(2);

    expect(textOf(element().querySelector('app-moon-undo app-message'))).toBe('Couldn\'t sync with Moon+.');
    expect(button('Undo: back to 12%')).toBeDefined();
  });

  it('lets only admins inspect a linked book, also while its progress isn\'t synced', async () => {
    const inspect = () => element().querySelector('a[href="/book/3/moon-sync"]');
    admin = true;
    await show({...LINKED, synced: false});
    expect(textOf(inspect())).toBe('Inspect');

    client.setQueryData(moonSyncQueryKeys.bookLinks(3), [NOT_LINKED]);
    await flushQueryAsync(2);
    expect(inspect()).toBeNull();
  });

  it('doesn\'t offer others to inspect a book', async () => {
    await show({...LINKED, synced: false});

    expect(element().querySelector('a')).toBeNull();
  });

  it('reads the history only once it is opened', async () => {
    await show(LINKED);
    await answerPull();

    button('Sync history')!.click();
    await flushQueryAsync(2);
    http.expectOne(`${URL}/history`).flush({entries: [], next: null});
    await flushQueryAsync(2);

    expect(textOf(element())).toContain('Nothing was synced yet.');
  });
});
