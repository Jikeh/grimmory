import {type Type} from '@angular/core';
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
import {moonSyncQueryKeys} from '../data/moon-sync-query-keys';
import type {MoonSyncHistoryEntry, MoonSyncWarning, MoonSyncWarnings} from '../data/moon-sync.models';
import {MoonBookWarningsComponent} from './moon-book-warnings.component';
import {MoonCardWarningComponent} from './moon-card-warning.component';
import {MoonSyncBannerComponent} from './moon-sync-banner.component';
import {MoonWarningOverviewComponent} from './moon-warning-overview.component';

const URL = `${API_CONFIG.BASE_URL}/api/v1/moon-sync`;
const FOLDER: MoonSyncWarning = {
  id: 1, kind: 'FOLDER_UNAVAILABLE', bookId: null, bookTitle: null, bookFileId: null, fileName: null, moonFileName: null, result: null, problem: 'FOLDER_NOT_SHARED',
  createdAt: '2026-12-26T10:00:00Z',
};
const NOT_READ: MoonSyncWarning = {
  id: 2, kind: 'PULL_FAILED', bookId: 3, bookTitle: 'Dune', bookFileId: 30, fileName: 'Dune.epub', moonFileName: 'Dune_12.epub', result: 'FAILED',
  problem: 'UNREACHABLE',
  createdAt: '2026-12-26T11:00:00Z',
};
const NOT_SENT: MoonSyncWarning = {...NOT_READ, id: 3, kind: 'PUSH_FAILED', problem: 'READ_ONLY'};
const NO_PLACE: MoonSyncWarning = {...NOT_READ, id: 4, kind: 'PUSH_SKIPPED', result: 'UNRESOLVABLE', problem: null};
const SKIPPED: MoonSyncWarning = {...NOT_READ, id: 5, kind: 'POSITION_SKIPPED', result: 'BACKWARDS', problem: null};
const SENT: MoonSyncHistoryEntry = {
  id: 9, createdAt: '2026-12-26T12:00:00Z', bookId: 3, bookTitle: 'Dune', bookFileId: 30, fileName: 'Dune.epub', direction: 'TO_MOON',
  kind: 'PROGRESS', result: 'APPLIED', note: null, problem: null, moonFileName: 'Dune.epub', moonPlace: '3@0#12', grimmoryPercent: 41.2,
  incomingPercent: 41.2, highlights: null, dryRun: false,
};

describe('Moon+ sync warnings', () => {
  let http: HttpTestingController;
  let fixture: ComponentFixture<unknown>;
  let isAdmin: boolean;

  beforeEach(() => {
    isAdmin = true;
    TestBed.configureTestingModule({
      imports: [getTranslocoModule()],
      providers: [
        ...createQueryClientHarness().providers,
        provideRouter([]),
        {provide: AuthService, useValue: createAuthServiceStub()},
        {provide: UserService, useValue: {currentUser: () => ({permissions: {admin: isAdmin}})}},
      ],
    });
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    http.verify();
    TestBed.resetTestingModule();
  });

  async function show(component: Type<unknown>, warnings: Partial<MoonSyncWarnings>, inputs: Record<string, unknown> = {}): Promise<void> {
    fixture = TestBed.createComponent(component);
    Object.entries(inputs).forEach(([name, value]) => fixture.componentRef.setInput(name, value));
    await answer(warnings);
  }

  async function answer(warnings: Partial<MoonSyncWarnings>): Promise<void> {
    await flushQueryAsync(2);
    http.expectOne(`${URL}/warnings`).flush({general: [], books: [], ...warnings});
    await flushQueryAsync(2);
  }

  async function change(warnings: Partial<MoonSyncWarnings>): Promise<void> {
    void TestBed.inject(QueryClient).invalidateQueries({queryKey: moonSyncQueryKeys.warnings()});
    await answer(warnings);
  }

  const element = () => fixture.nativeElement as HTMLElement;
  const text = () => element().textContent.replace(/\s+/g, ' ').trim();
  const button = (label: string) => [...element().querySelectorAll('button')].find(candidate => candidate.textContent.trim() === label);

  describe('on the home page', () => {
    it('says what keeps every book from syncing, with a link to the settings, until it works again', async () => {
      await show(MoonSyncBannerComponent, {general: [FOLDER], books: [NOT_READ]});

      expect(text()).toContain('Moon+ sync doesn\'t work right now. The service account can\'t see this folder.');
      expect(element().querySelector('a')?.getAttribute('href')).toBe('/settings?tab=device');
      expect(element().querySelectorAll('[role=alert]')).toHaveLength(1);

      await change({books: [NOT_READ]});
      expect(text()).toBe('');
      expect(element().classList).toContain('hidden');
    });

    it('has no link for a linked user who can\'t open the settings', async () => {
      isAdmin = false;
      await show(MoonSyncBannerComponent, {general: [FOLDER]});

      expect(text()).toContain('Moon+ sync doesn\'t work right now.');
      expect(element().querySelector('a')).toBeNull();
    });

    it('says that syncing all books failed', async () => {
      await show(MoonSyncBannerComponent, {general: [{...FOLDER, kind: 'SYNC_ALL_FAILED', problem: null}]});

      expect(text()).toContain('Syncing all books with Moon+ failed. The server\'s log has the details.');
    });
  });

  describe('on a book\'s card', () => {
    const icon = () => element().querySelector('[role=img]');

    it('shows an icon only for a book with a warning', async () => {
      await show(MoonCardWarningComponent, {general: [FOLDER], books: [NOT_READ]}, {bookIds: [4]});
      expect(icon()).toBeNull();

      fixture.componentRef.setInput('bookIds', [3]);
      await flushQueryAsync(2);
      expect(icon()?.getAttribute('aria-label')).toBe('Moon+ sync needs a look');
    });

    it('shows it for a series with such a book', async () => {
      await show(MoonCardWarningComponent, {books: [NOT_READ]}, {bookIds: [1, 2, 3]});

      expect(icon()).not.toBeNull();
    });
  });

  describe('on a book\'s page', () => {
    it('leaves skipped positions to their own notice, and other books to theirs', async () => {
      await show(MoonBookWarningsComponent, {books: [SKIPPED, {...NOT_READ, bookId: 4}]}, {bookId: 3});

      expect(text()).toBe('');
      expect(element().classList).toContain('hidden');
    });

    it('says what went wrong', async () => {
      await show(MoonBookWarningsComponent, {books: [NOT_READ]}, {bookId: 3});

      expect(text()).toContain('Couldn\'t read Moon+\'s position. The server can\'t reach Google Drive.');
    });

    it('names Moon+\'s file when that can\'t be read', async () => {
      await show(MoonBookWarningsComponent, {books: [{...NOT_READ, result: 'UNREADABLE', problem: null}]}, {bookId: 3});

      expect(text()).toContain('Moon+\'s position file Dune_12.epub.po holds no position');
    });

    it('tells highlights from the position', async () => {
      const highlights: MoonSyncWarning = {...NOT_READ, kind: 'HIGHLIGHTS_FAILED'};
      await show(MoonBookWarningsComponent, {books: [highlights, {...highlights, id: 6, result: 'UNREADABLE', problem: null}]}, {bookId: 3});

      expect(text()).toContain('Couldn\'t read Moon+\'s highlights. The server can\'t reach Google Drive.');
      expect(text()).toContain('Moon+\'s highlight file Dune_12.epub.an can\'t be understood.');
    });

    it('says why highlights weren\'t sent', async () => {
      const waiting: MoonSyncWarning = {...NOT_READ, kind: 'HIGHLIGHTS_WAITING', result: 'NO_MOON_FILE', problem: null};
      await show(MoonBookWarningsComponent, {
        books: [waiting, {...waiting, id: 6, kind: 'HIGHLIGHT_BLOCKED', result: 'UNRESOLVABLE'}, {...NOT_SENT, id: 7, kind: 'HIGHLIGHTS_NOT_SENT'}],
      }, {bookId: 3});

      expect(text()).toContain('Make one highlight or bookmark in it on the phone and close the book there.');
      expect(text()).toContain('because a bookmark or another highlight starts at the same character there.');
      expect(text()).toContain('Couldn\'t send Grimmory\'s highlights to Moon+. The service account can only view this folder.');
    });

    it('says why nothing was sent', async () => {
      await show(MoonBookWarningsComponent, {books: [NO_PLACE]}, {bookId: 3});

      expect(text()).toContain('Grimmory\'s position wasn\'t sent to Moon+: its exact place there isn\'t known.');
    });

    it('syncs the book when asked, and says what came of it', async () => {
      await show(MoonBookWarningsComponent, {books: [NOT_SENT]}, {bookId: 3});
      expect(text()).toContain('Couldn\'t send Grimmory\'s position to Moon+. The service account can only view this folder.');

      button('Sync now')!.click();
      await flushQueryAsync(2);
      http.expectOne({method: 'POST', url: `${URL}/books/3/sync`}).flush([SENT]);
      await answer({});

      expect(text()).toBe('Sent Grimmory\'s position to Moon+, 41.2%.');
    });

    it('goes on warning when that fails again', async () => {
      await show(MoonBookWarningsComponent, {books: [NOT_SENT]}, {bookId: 3});

      button('Sync now')!.click();
      await flushQueryAsync(2);
      http.expectOne({method: 'POST', url: `${URL}/books/3/sync`}).flush([{...SENT, result: 'FAILED', problem: 'READ_ONLY'}]);
      await answer({books: [NOT_SENT]});

      expect(text().match(/Couldn't send/g)).toHaveLength(1);
      expect(text()).toContain('Synced again, but this is still so.');
      expect(button('Sync now')!.disabled).toBe(false);
    });

    it('doesn\'t say so of a warning that came later', async () => {
      await show(MoonBookWarningsComponent, {books: [NOT_SENT]}, {bookId: 3});
      button('Sync now')!.click();
      await flushQueryAsync(2);
      http.expectOne({method: 'POST', url: `${URL}/books/3/sync`}).flush([SENT]);
      await answer({});

      await change({books: [NOT_READ]});

      expect(text()).toContain('Couldn\'t read Moon+\'s position.');
      expect(text()).not.toContain('Synced again');
    });

    it('names the files when several have a warning', async () => {
      await show(MoonBookWarningsComponent, {books: [NOT_READ, {...NOT_READ, id: 8, bookFileId: 31, fileName: 'Dune (illustrated).epub'}]}, {bookId: 3});

      expect(text()).toContain('Dune (illustrated).epub');
      expect(element().querySelectorAll('button')).toHaveLength(1);
    });
  });

  describe('in the settings', () => {
    it('lists every book with a warning, and what concerns all', async () => {
      await show(MoonWarningOverviewComponent, {general: [FOLDER], books: [NOT_READ, {...SKIPPED, bookId: 4, bookTitle: null, fileName: 'Emma.epub'}]});

      expect(text()).toContain('Moon+ sync doesn\'t work right now.');
      const items = [...element().querySelectorAll('li')];
      expect(items.map(item => item.querySelector('a')?.getAttribute('href'))).toEqual(['/book/3', '/book/4']);
      expect(items[0].textContent).toContain('Dune');
      expect(items[0].textContent).toContain('Couldn\'t read Moon+\'s position.');
      expect(items[1].textContent).toContain('Emma.epub');
      expect(items[1].textContent).toContain('Moon+\'s position wasn\'t taken over');
    });

    it('says when nothing is wrong', async () => {
      await show(MoonWarningOverviewComponent, {});

      expect(text()).toBe('Nothing is wrong right now.');
    });

    it('can try again when it can\'t be loaded', async () => {
      fixture = TestBed.createComponent(MoonWarningOverviewComponent);
      await flushQueryAsync(2);
      http.expectOne(`${URL}/warnings`).flush({message: 'no'}, {status: 400, statusText: 'Bad Request'});
      await flushQueryAsync(2);
      expect(text()).toContain('Couldn\'t load the warnings.');

      button('Try again')!.click();
      await answer({books: [NOT_READ]});
      expect(text()).toContain('Dune');
    });
  });
});
