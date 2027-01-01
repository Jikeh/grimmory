import {HttpTestingController} from '@angular/common/http/testing';
import {type ComponentFixture, TestBed} from '@angular/core/testing';
import {provideRouter} from '@angular/router';
import {QueryClient} from '@tanstack/angular-query';
import {afterEach, beforeEach, describe, expect, it} from 'vitest';

import {API_CONFIG} from '../../../core/config/api-config';
import {createAuthServiceStub, createQueryClientHarness, flushQueryAsync} from '../../../core/testing/query-testing';
import {getTranslocoModule} from '../../../core/testing/transloco-testing';
import {AuthService} from '../../../shared/service/auth.service';
import {UserService} from '../../settings/user-management/user.service';
import type {MoonSyncHistoryEntry} from '../data/moon-sync.models';
import {MoonHistoryComponent} from './moon-history.component';

const URL = `${API_CONFIG.BASE_URL}/api/v1/moon-sync`;
const ENTRY: MoonSyncHistoryEntry = {
  id: 9, createdAt: '2026-12-24T10:00:00Z', bookId: 3, bookTitle: 'Dune', bookFileId: 30, fileName: 'Dune.epub', direction: 'TO_GRIMMORY',
  kind: 'PROGRESS', result: 'APPLIED', note: null, problem: null, moonFileName: 'Dune_12.epub', moonPlace: '3@0#12', grimmoryPercent: null,
  incomingPercent: 33.8, highlights: null, dryRun: false,
};

describe('MoonHistoryComponent', () => {
  let fixture: ComponentFixture<MoonHistoryComponent>;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [MoonHistoryComponent, getTranslocoModule()],
      providers: [
        ...createQueryClientHarness().providers,
        provideRouter([]),
        {provide: AuthService, useValue: createAuthServiceStub()},
        {provide: UserService, useValue: {}},
      ],
    });
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    http.verify();
    TestBed.resetTestingModule();
  });

  async function show(bookId: number | null): Promise<void> {
    fixture = TestBed.createComponent(MoonHistoryComponent);
    fixture.componentRef.setInput('bookId', bookId);
    await flushQueryAsync(2);
  }

  async function answer(url: string, entries: readonly MoonSyncHistoryEntry[], next: number | null = null): Promise<void> {
    http.expectOne(request => request.urlWithParams === `${URL}${url}`).flush({entries, next});
    await flushQueryAsync(2);
  }

  const element = () => fixture.nativeElement as HTMLElement;
  const entries = () => [...element().querySelectorAll('app-moon-history-entry')].map(entry => entry.textContent!.replace(/\s+/g, ' ').trim());
  const more = () => [...element().querySelectorAll('button')].find(button => button.textContent!.trim() === 'Show more');

  it('says what was done, and why something wasn\'t', async () => {
    await show(3);
    await answer('/books/3/history', [
      ENTRY,
      {...ENTRY, id: 8, note: 'PERCENT_ONLY'},
      {...ENTRY, id: 7, result: 'BACKWARDS', grimmoryPercent: 60, incomingPercent: 0.4},
      {...ENTRY, id: 2, result: 'BACKWARDS', grimmoryPercent: 78, incomingPercent: 66.9},
      {...ENTRY, id: 1, result: 'APART', grimmoryPercent: 20, incomingPercent: 66.9},
      {...ENTRY, id: 6, result: 'OTHER_COPY', kind: 'LINK', incomingPercent: null},
      {...ENTRY, id: 3, direction: 'TO_MOON', kind: 'LINK', incomingPercent: null},
      {...ENTRY, id: 5, result: 'FAILED', problem: 'UNREACHABLE', incomingPercent: null},
      {...ENTRY, id: 4, result: 'FAILED', incomingPercent: null},
    ]);

    expect(entries()).toEqual([
      'Took over Moon+\'s position, 33.8%.',
      'Took over Moon+\'s position, 33.8%. Its exact place wasn\'t found in Grimmory\'s file, so only the percentage was used.',
      'Kept Grimmory\'s position, 60%. Moon+ went back to the start of the book, 0.4%, as after a reset.',
      'Kept Grimmory\'s position, 78%. Moon+\'s is behind it, at 66.9%.',
      'Kept Grimmory\'s position, 20%, until you choose or read on here. Moon+ was at 66.9%, and neither side knew the other\'s place.',
      'Moon+ also has Dune_12.epub. It isn\'t synced with this book.',
      'Moon+ downloaded the book, so its files in Moon+\'s folder now go by that name, Dune_12.epub.',
      'Couldn\'t read Moon+\'s position. The server can\'t reach Google Drive. Check its internet connection.',
      'Something went wrong in Grimmory. The server\'s log has the details.',
    ]);
    expect(element().querySelector('a')).toBeNull();
    expect(element().querySelector('li')!.textContent).toContain('Dune.epub');
    expect(more()).toBeUndefined();
  });

  it('says what someone chose', async () => {
    const chosen: MoonSyncHistoryEntry = {...ENTRY, grimmoryPercent: 60, incomingPercent: 0.4};
    await show(3);
    await answer('/books/3/history', [
      {...chosen, result: 'KEPT'},
      {...chosen, id: 8, result: 'KEPT', dryRun: true},
      {...chosen, id: 7, result: 'UNDONE', incomingPercent: 78},
      {...chosen, id: 6, result: 'UNDONE', incomingPercent: 78, dryRun: true},
    ]);

    expect(entries()).toEqual([
      'You kept Grimmory\'s position, 60%, instead of Moon+\'s, 0.4%.',
      'Dry run Would keep Grimmory\'s position, 60%, instead of Moon+\'s, 0.4%.',
      'Undid the last sync: Grimmory went back from 60% to 78%.',
      'Dry run Would undo the last sync: Grimmory would go back from 60% to 78%.',
    ]);
  });

  it('says what was sent to Moon+, and why something wasn\'t', async () => {
    const sent: MoonSyncHistoryEntry = {...ENTRY, direction: 'TO_MOON', grimmoryPercent: 41.2, incomingPercent: 40.9};
    await show(3);
    await answer('/books/3/history', [
      {...sent, note: 'INEXACT'},
      {...sent, id: 8, dryRun: true},
      {...sent, id: 7, result: 'STALE'},
      {...sent, id: 6, result: 'UNRESOLVABLE'},
      {...sent, id: 5, result: 'NO_DEVICE_ID'},
      {...sent, id: 4, result: 'FAILED', problem: 'READ_ONLY'},
      {...sent, id: 3, result: 'FAILED'},
    ]);

    expect(entries()).toEqual([
      'Sent Grimmory\'s position to Moon+, 41.2%. The place can be off by a few words, or by more if the phone has another edition.',
      'Dry run Would send Grimmory\'s position to Moon+, 41.2%.',
      expect.stringMatching(/^Didn't send Grimmory's position, 41\.2%: the book is back /),
      expect.stringMatching(/^Didn't send Grimmory's position, 41\.2%: its exact place /),
      expect.stringMatching(/^Didn't send Grimmory's position, 41\.2%: Moon\+ has written no position /),
      'Couldn\'t send Grimmory\'s position to Moon+. The service account can only view this folder. Share it as Editor.',
      'Couldn\'t send Grimmory\'s position to Moon+. The server\'s log has the details.',
    ]);
  });

  it('says what was done with highlights, and which were left out', async () => {
    const none = {added: 0, changed: 0, replaced: 0, deleted: 0, kept: 0, paired: 0, leftOut: 0, examples: []};
    const highlights: MoonSyncHistoryEntry = {...ENTRY, kind: 'HIGHLIGHTS', moonPlace: null, incomingPercent: null, highlights: none};
    await show(3);
    await answer('/books/3/history', [
      {...highlights, highlights: {...none, added: 2}},
      {...highlights, id: 8, highlights: {...none, added: 1, changed: 2, replaced: 3, deleted: 0, kept: 4, paired: 5}},
      {
        ...highlights, id: 7, result: 'UNRESOLVABLE', dryRun: true,
        highlights: {...none, leftOut: 3, examples: [{text: 'So it goes', problem: 'OTHER_TEXT'}, {text: 'Fear is', problem: 'TOO_LONG'}]},
      },
      {...highlights, id: 6, highlights: null, result: 'UNREADABLE'},
      {...highlights, id: 5, highlights: null, result: 'FAILED', problem: 'UNREACHABLE'},
      {...highlights, id: 4, highlights: null, result: 'FAILED'},
    ]);

    // Every item of the list is on a line of its own.
    expect(entries()).toEqual([
      'Highlights from Moon+: 2 new.',
      'Highlights from Moon+: 1 new, 2 changed, 3 changed on both sides and later in Moon+, 4 left as they are here, 5 that were here already.',
      'Dry run What would be done with highlights from Moon+: 3 left out. "So it goes": Grimmory\'s file has another text there, as in another edition of the book.'
        + '"Fear is": the text or its note is longer than Grimmory keeps.And 1 more.',
      'Moon+\'s highlight file Dune_12.epub.an can\'t be understood.',
      'Couldn\'t read Moon+\'s highlights. The server can\'t reach Google Drive. Check its internet connection.',
      'Couldn\'t bring Moon+\'s highlights to Grimmory. The server\'s log has the details.',
    ]);
  });

  it('says which highlights were sent to Moon+, and which weren\'t', async () => {
    const none = {added: 0, changed: 0, replaced: 0, deleted: 0, kept: 0, paired: 0, leftOut: 0, examples: []};
    const sent: MoonSyncHistoryEntry = {...ENTRY, kind: 'HIGHLIGHTS', direction: 'TO_MOON', moonPlace: null, incomingPercent: null, highlights: none};
    await show(3);
    await answer('/books/3/history', [
      {...sent, highlights: {...none, added: 2, changed: 1, replaced: 1}},
      {...sent, id: 9, result: 'MOON_NEWER', highlights: {...none, kept: 1}},
      {
        ...sent, id: 8, result: 'UNRESOLVABLE', dryRun: true,
        highlights: {...none, leftOut: 2, examples: [{text: 'So it goes', problem: 'OCCUPIED'}, {text: 'Fear is', problem: 'NO_PLACE'}]},
      },
      {...sent, id: 7, result: 'NO_MOON_FILE', highlights: {...none, leftOut: 3}},
      {...sent, id: 6, highlights: null, result: 'UNREADABLE'},
      {...sent, id: 5, highlights: null, result: 'FAILED', problem: 'READ_ONLY'},
      {...sent, id: 4, highlights: null, result: 'FAILED'},
    ]);

    expect(entries()).toEqual([
      'Highlights sent to Moon+: 2 new, 1 changed, 1 changed on both sides and later here.',
      'Highlights sent to Moon+: 1 left as they are in Moon+, where they were changed later.',
      'Dry run What would be done with highlights for Moon+: 2 left out. "So it goes": a bookmark or another highlight starts at the same character in Moon+, '
        + 'which can\'t keep both. In a PDF, it can also be within this one, or have the same text on that page."Fear is": it goes over two parts of a chapter in Moon+, or its place there isn\'t known.',
      'Highlights waiting to be sent to Moon+: 3. It has no highlight file for this book yet. Make one highlight or bookmark in it on the phone and close the book there. If Create highlight files is off in the settings, you can turn it on instead, but not for a PDF. If neither helps, the switches guide says what else can hold them back.',
      'Moon+\'s highlight file Dune_12.epub.an can\'t be understood.',
      'Couldn\'t send Grimmory\'s highlights to Moon+. The service account can only view this folder. Share it as Editor.',
      'Couldn\'t send Grimmory\'s highlights to Moon+. The server\'s log has the details.',
    ]);
  });

  it('stays empty when reading it again fails', async () => {
    await show(3);
    await answer('/books/3/history', []);
    void TestBed.inject(QueryClient).invalidateQueries();
    await flushQueryAsync(2);
    http.expectOne(`${URL}/books/3/history`).flush(null, {status: 500, statusText: 'Down'});
    await flushQueryAsync(2);

    expect(element().textContent).toContain('Nothing was synced yet');
  });

  it('names the book in the history of all, and reads on', async () => {
    await show(null);
    await answer('/history', [ENTRY], 9);
    expect(element().querySelector('a')!.getAttribute('href')).toBe('/book/3');

    more()!.click();
    await flushQueryAsync(2);
    await answer('/history?before=9', [{...ENTRY, id: 2, bookTitle: null}]);

    expect([...element().querySelectorAll('a')].map(link => link.textContent!.trim())).toEqual(['Dune', 'Dune.epub']);
    expect(more()).toBeUndefined();
  });
});
