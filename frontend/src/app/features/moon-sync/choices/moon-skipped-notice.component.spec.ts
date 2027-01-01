import {HttpTestingController} from '@angular/common/http/testing';
import {type ComponentFixture, TestBed} from '@angular/core/testing';
import {QueryClient} from '@tanstack/angular-query';
import {afterEach, beforeEach, describe, expect, it} from 'vitest';

import {API_CONFIG} from '../../../core/config/api-config';
import {createAuthServiceStub, createQueryClientHarness, flushQueryAsync} from '../../../core/testing/query-testing';
import {getTranslocoModule} from '../../../core/testing/transloco-testing';
import {AuthService} from '../../../shared/service/auth.service';
import {bookQueryKeys} from '../../book/data/book-query-keys';
import {UserService} from '../../settings/user-management/user.service';
import {MoonSyncCommandService} from '../data/moon-sync-command.service';
import type {MoonBookLink, MoonSyncHistoryEntry} from '../data/moon-sync.models';
import {MoonSkippedNoticeComponent} from './moon-skipped-notice.component';

const URL = `${API_CONFIG.BASE_URL}/api/v1/moon-sync/books/3`;
const LINKED: MoonBookLink = {
  bookId: 3, bookTitle: 'Dune', bookFileId: 30, fileName: 'Dune.epub', state: 'LINKED', moonFileName: 'Dune_12.epub',
  matchedAt: '2026-12-23T10:00:00Z', synced: true, outdatedHighlights: 0,
};
const SKIPPED: MoonSyncHistoryEntry = {
  id: 7, createdAt: '2026-12-24T10:00:00Z', bookId: 3, bookTitle: 'Dune', bookFileId: 30, fileName: 'Dune.epub', direction: 'TO_GRIMMORY',
  kind: 'PROGRESS', result: 'BACKWARDS', note: null, problem: null, moonFileName: 'Dune_12.epub', moonPlace: '0@0#0', grimmoryPercent: 70,
  incomingPercent: 0.4, highlights: null, dryRun: false,
};

describe('MoonSkippedNoticeComponent', () => {
  let fixture: ComponentFixture<MoonSkippedNoticeComponent>;
  let http: HttpTestingController;
  let client: QueryClient;

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [MoonSkippedNoticeComponent, getTranslocoModule()],
      providers: [
        ...createQueryClientHarness().providers,
        {provide: AuthService, useValue: createAuthServiceStub()},
        {provide: UserService, useValue: {}},
      ],
    });
    http = TestBed.inject(HttpTestingController);
    client = TestBed.inject(QueryClient);
    client.setQueryData(bookQueryKeys.detail(3, true), {});
  });

  afterEach(() => {
    http.verify();
    TestBed.resetTestingModule();
  });

  async function show(...skipped: readonly MoonSyncHistoryEntry[]): Promise<void> {
    fixture = TestBed.createComponent(MoonSkippedNoticeComponent);
    document.body.append(element());
    fixture.componentRef.setInput('bookId', 3);
    await flushQueryAsync(2);
    http.expectOne(`${URL}/links`).flush([LINKED]);
    await flushQueryAsync(2);
    await answerChoices(...skipped);
  }

  async function answerChoices(...skipped: readonly MoonSyncHistoryEntry[]): Promise<void> {
    http.expectOne(`${URL}/choices`).flush({skipped, undoable: []});
    await flushQueryAsync(2);
  }

  async function choose(label: string, path: string, ...entries: readonly MoonSyncHistoryEntry[]): Promise<void> {
    button(label)!.click();
    await flushQueryAsync(2);
    http.expectOne({method: 'POST', url: `${URL}/history/7/${path}`}).flush(entries);
    await flushQueryAsync(2);
    await answerChoices();
  }

  const element = () => fixture.nativeElement as HTMLElement;
  const text = () => element().textContent.replace(/\s+/g, ' ').trim();
  const button = (label: string) => [...element().querySelectorAll('button')].find(candidate => candidate.textContent.trim() === label);
  const bookIsStale = () => client.getQueryState(bookQueryKeys.detail(3, true))?.isInvalidated;

  it('shows nothing and takes no room when nothing was left alone', async () => {
    await show();

    expect(text()).toBe('');
    expect(element().classList).toContain('hidden');
  });

  it('asks for nothing when the book isn\'t synced', async () => {
    fixture = TestBed.createComponent(MoonSkippedNoticeComponent);
    fixture.componentRef.setInput('bookId', 3);
    await flushQueryAsync(2);
    http.expectOne(`${URL}/links`).flush([]);
    await flushQueryAsync(2);

    http.expectNone(`${URL}/choices`);
  });

  it('says where both sides are, and why', async () => {
    await show(SKIPPED);

    expect(element().classList).not.toContain('hidden');
    expect(text()).toMatch(/^Moon\+'s position wasn't taken over ?Moon\+ is back at the start of the book, 0\.4%, while Grimmory is at 70%\./);
  });

  it('explains an old position differently', async () => {
    await show({...SKIPPED, result: 'STALE', incomingPercent: 66.9});

    expect(text()).toContain('Moon+ is at 66.9%, where it was once before, while Grimmory is at 70%.');
  });

  it('doesn\'t call a place further on the start of the book', async () => {
    await show({...SKIPPED, incomingPercent: 66.9});

    expect(text()).toContain('Moon+ is at 66.9%, behind Grimmory at 70%, and may have opened the book without knowing that place.');
  });

  it('takes over Moon+\'s position when asked', async () => {
    await show(SKIPPED);
    await choose('Use Moon+\'s position, 0.4%', 'use-moon', {...SKIPPED, id: 8, result: 'APPLIED'});

    expect(text()).toBe('Took over Moon+\'s position, 0.4%. Grimmory was at 70%.');
    expect(document.activeElement?.localName).toBe('app-moon-choice-result');
    expect(bookIsStale()).toBe(true);
  });

  it('keeps Grimmory\'s position when asked, and says that it was sent', async () => {
    await show(SKIPPED);
    await choose('Keep Grimmory\'s, 70%', 'keep-grimmory', {...SKIPPED, id: 8, result: 'KEPT'},
      {...SKIPPED, id: 9, direction: 'TO_MOON', result: 'APPLIED'});

    expect(text()).toMatch(/^You kept Grimmory's position, 70%, instead of Moon\+'s, 0\.4%\. ?Sent Grimmory's position to Moon\+, 70%\.$/);
    expect(bookIsStale()).toBe(false);
    http.expectOne(`${URL}/links`).flush([LINKED]);
  });

  it('takes back what it said once something else was done', async () => {
    await show(SKIPPED);
    await choose('Use Moon+\'s position, 0.4%', 'use-moon', {...SKIPPED, id: 8, result: 'APPLIED'});

    const undo = client.getMutationCache().build(client, TestBed.inject(MoonSyncCommandService).decide()).execute({bookId: 3, entryId: 8, choice: 'undo'});
    await flushQueryAsync(2);
    http.expectOne({method: 'POST', url: `${URL}/history/8/undo`}).flush([]);
    await flushQueryAsync(2);
    await answerChoices();
    await undo;
    await flushQueryAsync(2);

    expect(text()).toBe('');
  });

  it('says when it was settled in the meantime', async () => {
    await show(SKIPPED);
    await choose('Use Moon+\'s position, 0.4%', 'use-moon');

    expect(text()).toBe('Nothing was changed: the book was synced again in the meantime, or its position is gone from Moon+\'s folder.');
  });

  it('names the file when several were left alone', async () => {
    await show(SKIPPED, {...SKIPPED, id: 8, bookFileId: 31, fileName: 'Dune (illustrated).epub'});

    expect(text()).toContain('Dune (illustrated).epub');
  });
});
