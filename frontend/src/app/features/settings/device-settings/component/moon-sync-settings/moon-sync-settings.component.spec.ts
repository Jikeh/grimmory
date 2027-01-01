import {HttpTestingController, type TestRequest} from '@angular/common/http/testing';
import {type ComponentFixture, TestBed} from '@angular/core/testing';
import {provideRouter} from '@angular/router';
import {onlineManager, QueryClient} from '@tanstack/angular-query';
import {of} from 'rxjs';
import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest';

import {API_CONFIG} from '../../../../../core/config/api-config';
import {createAuthServiceStub, createQueryClientHarness, flushQueryAsync} from '../../../../../core/testing/query-testing';
import {getTranslocoModule} from '../../../../../core/testing/transloco-testing';
import {AuthService} from '../../../../../shared/service/auth.service';
import {bookQueryKeys} from '../../../../book/data/book-query-keys';
import {moonSyncQueryKeys} from '../../../../moon-sync/data/moon-sync-query-keys';
import type {
  MoonConnectionTestResult, MoonLinkOverview, MoonSyncAllRun, MoonSyncHistoryEntry, MoonSyncSettings, MoonSyncSettingsResponse,
} from '../../../../moon-sync/data/moon-sync.models';
import {UserService} from '../../../user-management/user.service';
import {MoonSyncSettingsComponent} from './moon-sync-settings.component';

const URL = `${API_CONFIG.BASE_URL}/api/v1/moon-sync`;
const SAVE = {method: 'PUT', url: `${URL}/settings?askBeforeSending=true`};
const SAVE_CONFIRMED = {method: 'PUT', url: `${URL}/settings?askBeforeSending=false`};
const NO_FORMATS = {epub: false, mobi: false, pdf: false};
const DEFAULTS: MoonSyncSettings = {
  connection: {enabled: false, linkedUserId: null, driveFolderId: null, serviceAccountFile: null},
  progress: {enabled: false, exactToGrimmory: NO_FORMATS, exactToMoon: NO_FORMATS, startInMoon: false, startOnDownloadOnly: false, deviceId: 'GRIMMORY'},
  highlights: {toGrimmory: false, toMoon: false, pdfToMoon: false, deleteInGrimmory: false, deleteInMoon: false, createMoonFiles: false},
  running: {dryRun: false, sweepEnabled: false, sweepIntervalMinutes: 60, pullWaitSeconds: 3},
};
const CONNECTED: MoonSyncSettings = {
  ...DEFAULTS,
  connection: {enabled: false, linkedUserId: 7, driveFolderId: 'folder1', serviceAccountFile: null},
};
const NO_LINKS: MoonLinkOverview = {linked: [], unlinked: [], problem: null, linking: false, spareFiles: null};
const OTHER_COPY: MoonSyncHistoryEntry = {
  id: 1, createdAt: '2026-12-24T10:00:00Z', bookId: 3, bookTitle: 'Dune', bookFileId: 4, fileName: 'Dune.epub', direction: 'TO_GRIMMORY',
  kind: 'LINK', result: 'OTHER_COPY', note: null, problem: null, moonFileName: 'Dune_2.epub', moonPlace: null, grimmoryPercent: null,
  incomingPercent: null, highlights: null, dryRun: false,
};

describe('MoonSyncSettingsComponent', () => {
  let fixture: ComponentFixture<MoonSyncSettingsComponent>;
  let http: HttpTestingController;
  let stored: MoonSyncSettings;
  let run: MoonSyncAllRun;

  beforeEach(() => {
    run = {running: false, done: 0, total: 0, failed: 0, problem: null, unexpected: false, dryRun: false, startedAt: null};
    const harness = createQueryClientHarness();
    TestBed.configureTestingModule({
      imports: [MoonSyncSettingsComponent, getTranslocoModule()],
      providers: [
        ...harness.providers,
        provideRouter([]),
        {provide: AuthService, useValue: createAuthServiceStub()},
        {provide: UserService, useValue: {getUsers: vi.fn(() => of([{id: 7, username: 'reader', name: 'Reader'}]))}},
      ],
    });
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    http.verify();
    TestBed.resetTestingModule();
  });

  async function show(settings: MoonSyncSettings): Promise<void> {
    stored = settings;
    fixture = TestBed.createComponent(MoonSyncSettingsComponent);
    await answer();
  }

  /** Lets the page run, answering its reads from what is stored. */
  async function answer(links: MoonLinkOverview = NO_LINKS, history: readonly MoonSyncHistoryEntry[] = []): Promise<void> {
    // After a save it reads one after another.
    for (let round = 0; round < 5; round++) {
      await flushQueryAsync(2);
      const response: MoonSyncSettingsResponse = {settings: stored, defaultServiceAccountFile: '/run/secrets/moon.json', booksToConfirm: null};
      http.match({method: 'GET', url: `${URL}/settings`}).filter(open).forEach(request => request.flush(response));
      http.match({method: 'GET', url: `${URL}/history`}).filter(open).forEach(request => request.flush({entries: history, next: null}));
      http.match({method: 'GET', url: `${URL}/links`}).filter(open).forEach(request => request.flush(links));
      http.match({method: 'GET', url: `${URL}/warnings`}).filter(open).forEach(request => request.flush({general: [], books: []}));
      http.match({method: 'GET', url: `${URL}/sync-all`}).filter(open).forEach(request => request.flush(run));
    }
    await flushQueryAsync(2);
  }

  /** The settings the page wants stored; they are, before the page goes on. */
  async function save(expected = SAVE): Promise<MoonSyncSettings> {
    await flushQueryAsync(2);
    const request = http.expectOne(expected);
    stored = request.request.body as MoonSyncSettings;
    request.flush({settings: stored, defaultServiceAccountFile: null, booksToConfirm: null});
    await answer();
    return stored;
  }

  /** Grimmory doesn't store what the page wants to, as it would send to Moon+ for so many books. */
  async function refuseUntilConfirmed(books: number): Promise<MoonSyncSettings> {
    await flushQueryAsync(2);
    const request = http.expectOne(SAVE);
    request.flush({settings: stored, defaultServiceAccountFile: null, booksToConfirm: books});
    await answer();
    return request.request.body as MoonSyncSettings;
  }

  const question = () => document.querySelector<HTMLElement>('[role=alertdialog]');

  async function choose(label: string): Promise<void> {
    [...question()!.querySelectorAll('button')].find(candidate => candidate.textContent.trim() === label)!.click();
    await flushQueryAsync(2);
  }

  const element = () => fixture.nativeElement as HTMLElement;
  const text = () => element().textContent ?? '';
  const switches = () => [...element().querySelectorAll<HTMLInputElement>('input[role=switch]')];

  function control(label: string): HTMLInputElement {
    const found = [...element().querySelectorAll('label')].find(candidate => candidate.textContent?.trim() === label);
    return element().querySelector<HTMLInputElement>(`#${found?.htmlFor}`)!;
  }

  function button(label: string): HTMLButtonElement {
    return [...element().querySelectorAll('button')].find(candidate => candidate.textContent?.trim() === label)!;
  }

  function type(label: string, value: string): void {
    const input = control(label);
    input.value = value;
    input.dispatchEvent(new Event('input'));
  }

  it('shows every switch off at first, and none that can turn sync on before it is connected', async () => {
    await show(DEFAULTS);

    expect(switches()).toHaveLength(18);
    expect(switches().filter(input => input.checked)).toEqual([]);
    expect(control('Enable Moon+ sync').disabled).toBe(true);
    expect(text()).toContain('Choose the linked user and the Drive folder and save the connection first.');
    expect(control('Service account key file').placeholder).toBe('/run/secrets/moon.json');
    expect(text()).not.toContain('Linked books');
  });

  it('saves the connection only when asked', async () => {
    await show({...DEFAULTS, connection: {...DEFAULTS.connection, linkedUserId: 7}});
    expect(button('Save connection').disabled).toBe(true);

    type('Drive folder', ' folder1 ');
    await flushQueryAsync();
    http.expectNone(SAVE);
    button('Save connection').click();

    expect((await save()).connection).toEqual({enabled: false, linkedUserId: 7, driveFolderId: 'folder1', serviceAccountFile: null});
    expect(button('Save connection').disabled).toBe(true);
    expect(control('Enable Moon+ sync').disabled).toBe(false);
  });

  it('saves a switch when it is flipped, on top of one that is still being saved', async () => {
    await show(CONNECTED);

    control('Sync progress').click();
    await flushQueryAsync(2);
    control('Moon+ to Grimmory').click();
    const first = await save();
    const second = await save();

    expect(first).toEqual({...CONNECTED, progress: {...CONNECTED.progress, enabled: true}});
    expect(second).toEqual({...first, highlights: {...first.highlights, toGrimmory: true}});
  });

  it('keeps a switch that waits while the one before it is saved', async () => {
    await show(CONNECTED);

    control('Sync progress').click();
    await flushQueryAsync(2);
    control('Moon+ to Grimmory').click();
    await save();
    expect(control('Moon+ to Grimmory').checked).toBe(true);
    control('Dry run').click();
    await save();
    const last = await save();

    expect(last).toEqual({
      ...CONNECTED,
      progress: {...CONNECTED.progress, enabled: true},
      highlights: {...CONNECTED.highlights, toGrimmory: true},
      running: {...CONNECTED.running, dryRun: true},
    });
  });

  it('is turned on only with the connection that is saved', async () => {
    await show(CONNECTED);
    type('Drive folder', 'folder2');
    await flushQueryAsync();

    expect(control('Enable Moon+ sync').disabled).toBe(true);
  });

  it('keeps what is typed in the connection when sync is turned off', async () => {
    await show({...CONNECTED, connection: {...CONNECTED.connection, enabled: true}});
    type('Drive folder', 'folder2');
    await flushQueryAsync();

    control('Enable Moon+ sync').click();

    expect((await save()).connection).toEqual(CONNECTED.connection);
    expect(control('Drive folder').value).toBe('folder2');
  });

  it('keeps what is typed in the connection while a switch is saved', async () => {
    await show(CONNECTED);
    type('Drive folder', 'folder2');

    control('Dry run').click();

    expect((await save()).connection.driveFolderId).toBe('folder1');
    expect(control('Drive folder').value).toBe('folder2');
  });

  it('switches one format of one direction', async () => {
    await show(CONNECTED);

    element().querySelector<HTMLInputElement>('#moon-exactToMoon-mobi')!.click();

    expect((await save()).progress).toEqual({...CONNECTED.progress, exactToMoon: {...NO_FORMATS, mobi: true}});
  });

  it('starts books in Moon+ once that is turned on', async () => {
    await show(CONNECTED);

    control('Start books in Moon+').click();

    expect((await save()).progress).toEqual({...CONNECTED.progress, startInMoon: true});
  });

  it('offers to wait for the download only when books are started', async () => {
    await show(CONNECTED);

    expect(control('Only when Moon+ downloads the book').disabled).toBe(true);
  });

  it('waits for the download once that is turned on', async () => {
    await show({...CONNECTED, progress: {...CONNECTED.progress, startInMoon: true}});
    control('Only when Moon+ downloads the book').click();

    expect((await save()).progress).toEqual({...CONNECTED.progress, startInMoon: true, startOnDownloadOnly: true});
  });

  it.each([
    [987, "Spare files left to make Moon+'s files from: 987"],
    [0, "There are no spare files, so Grimmory can't make any of Moon+'s files."],
  ])('says so when %s spare files are left', async (spareFiles, message) => {
    stored = {...CONNECTED, connection: {...CONNECTED.connection, enabled: true}};
    fixture = TestBed.createComponent(MoonSyncSettingsComponent);
    await answer({...NO_LINKS, spareFiles});

    expect(text()).toContain(message);
  });

  it('says nothing about spare files while Grimmory makes none of Moon+\'s files', async () => {
    await show({...CONNECTED, connection: {...CONNECTED.connection, enabled: true}});

    expect(text()).toContain('Linked (0)');
    expect(text()).not.toContain('pare files');
  });

  it('syncs all books when asked, and shows how far that is', async () => {
    await show({...CONNECTED, connection: {...CONNECTED.connection, enabled: true}});
    const client = TestBed.inject(QueryClient);
    client.setQueryData(bookQueryKeys.detail(3, true), {});
    expect(text()).not.toContain('Last run');

    button('Sync all').click();
    await flushQueryAsync(2);
    run = {...run, running: true, startedAt: '2026-12-26T10:00:00Z'};
    http.expectOne({method: 'POST', url: `${URL}/sync-all`}).flush(run);
    await flushQueryAsync(2);
    expect(text()).toContain('Linking Moon+\'s new books');

    run = {...run, done: 3, total: 42};
    client.setQueryData(moonSyncQueryKeys.syncAll(), run);
    await flushQueryAsync(2);
    expect(text()).toContain('Syncing books: 3 of 42');

    run = {...run, running: false, done: 42, failed: 1};
    client.setQueryData(moonSyncQueryKeys.syncAll(), run);
    await answer();
    expect(text()).toMatch(/Last run .*, not a dry run: 42 books synced, 1 of them failed\./);
    expect(client.getQueryState(bookQueryKeys.detail(3, true))?.isInvalidated).toBe(true);
  });

  it('reads the books again also after a run that was over before it was seen running', async () => {
    run = {...run, done: 2, total: 2, startedAt: '2026-12-26T10:00:00Z'};
    await show({...CONNECTED, connection: {...CONNECTED.connection, enabled: true}});
    const client = TestBed.inject(QueryClient);
    client.setQueryData(bookQueryKeys.detail(3, true), {});
    const isStale = () => client.getQueryState(bookQueryKeys.detail(3, true))?.isInvalidated;
    await flushQueryAsync(2);
    expect(isStale()).toBe(false);

    run = {...run, startedAt: '2026-12-26T11:00:00Z'};
    client.setQueryData(moonSyncQueryKeys.syncAll(), run);
    await answer();

    expect(isStale()).toBe(true);
  });

  it.each([
    [{running: true}, 'Dry run: linking Moon+\'s new books…'],
    [{running: true, done: 3, total: 42}, 'Dry run: looking at books, 3 of 42…'],
    [{done: 42, total: 42}, ', a dry run: 42 books looked at, nothing changed. The sync history says what would be done.'],
    [{done: 42, total: 42, failed: 1}, ', a dry run: 42 books looked at, nothing changed. 1 of them failed.'],
    [{done: 1, total: 42, failed: 1, problem: 'UNREACHABLE'}, ', a dry run: ended early, after 1 of 42 books. Nothing changed.'],
    [{unexpected: true}, ', a dry run: something went wrong in Grimmory.'],
  ] as const)('says that %j was a dry run', async (state, message) => {
    run = {...run, dryRun: true, startedAt: '2026-12-26T10:00:00Z', ...state};

    await show({...CONNECTED, connection: {...CONNECTED.connection, enabled: true}});

    expect(text()).toContain(message);
  });

  it('says when syncing all books ended early', async () => {
    run = {...run, done: 1, total: 42, failed: 1, problem: 'UNREACHABLE', startedAt: '2026-12-26T10:00:00Z'};

    await show({...CONNECTED, connection: {...CONNECTED.connection, enabled: true}});

    expect(text()).toMatch(/Last run .*: ended early, after 1 of 42 books\./);
  });

  it('doesn\'t call a run that broke off a success', async () => {
    run = {...run, unexpected: true, startedAt: '2026-12-26T10:00:00Z'};

    await show({...CONNECTED, connection: {...CONNECTED.connection, enabled: true}});

    expect(text()).toMatch(/Last run .*: something went wrong in Grimmory\. The server's log has the details\./);
  });

  it('saves a number once the field is left, and only one in range', async () => {
    await show(CONNECTED);

    type('Wait before opening a book', '99');
    await flushQueryAsync();
    control('Wait before opening a book').dispatchEvent(new Event('blur'));
    await flushQueryAsync();
    http.expectNone(SAVE);
    expect(control('Wait before opening a book').value).toBe('3');

    type('Wait before opening a book', '5');
    control('Wait before opening a book').dispatchEvent(new Event('blur'));
    expect((await save()).running.pullWaitSeconds).toBe(5);
  });

  it('can have the reader open a book without waiting', async () => {
    await show(CONNECTED);

    type('Wait before opening a book', '0');
    control('Wait before opening a book').dispatchEvent(new Event('blur'));

    expect((await save()).running.pullWaitSeconds).toBe(0);
  });

  it('puts a switch back when saving fails', async () => {
    await show(CONNECTED);

    control('Sync progress').click();
    await flushQueryAsync(2);
    expect(control('Sync progress').checked).toBe(true);
    http.expectOne(SAVE).flush({message: 'no'}, {status: 400, statusText: 'Bad Request'});
    await answer();

    expect(control('Sync progress').checked).toBe(false);
  });

  it('shows no switch as saved when neither saving nor reading what is stored works', async () => {
    await show(CONNECTED);

    control('Dry run').click();
    await flushQueryAsync(2);
    http.expectOne(SAVE).flush(null, {status: 403, statusText: 'Forbidden'});
    for (let read = 0; read < 2; read++) {
      await flushQueryAsync(2);
      http.expectOne({method: 'GET', url: `${URL}/settings`}).flush(null, {status: 403, statusText: 'Forbidden'});
    }
    await flushQueryAsync(2);
    expect(switches()).toEqual([]);
    expect(text()).toContain('Couldn\'t load the Moon+ sync settings.');

    button('Try again').click();
    await answer();
    expect(control('Dry run').checked).toBe(false);
  });

  it('tries to save also when the browser says that it is offline, and doesn\'t wait with a switch that looks on', async () => {
    await show(CONNECTED);
    onlineManager.setOnline(false);
    try {
      control('Dry run').click();
      await flushQueryAsync(2);
      http.expectOne(SAVE).error(new ProgressEvent('error'));
      await flushQueryAsync(2);
      expect(switches()).toEqual([]);
      expect(text()).toContain('Couldn\'t load the Moon+ sync settings.');
    } finally {
      onlineManager.setOnline(true);
    }
    await answer();
    expect(control('Dry run').checked).toBe(false);
  });

  describe('when a switch sends to Moon+ for every linked book', () => {
    const SENDING = {...CONNECTED, connection: {...CONNECTED.connection, enabled: true}};
    const SENT = {...SENDING, highlights: {...SENDING.highlights, toMoon: true}};

    it('asks first, with the switch still off', async () => {
      await show(SENDING);

      control('Grimmory to Moon+').click();
      expect(await refuseUntilConfirmed(44)).toEqual(SENT);

      expect(control('Grimmory to Moon+').checked).toBe(false);
      expect(question()!.textContent).toContain('Send to Moon+ for every linked book?');
      expect(question()!.textContent).toContain('Linked books to sync: 44.');
      expect(question()!.contains(document.activeElement)).toBe(true);
      expect(document.activeElement?.tagName).not.toBe('BUTTON');
    });

    it('does a dry run first', async () => {
      await show(SENDING);
      control('Grimmory to Moon+').click();
      await refuseUntilConfirmed(44);

      await choose('Dry run first');

      expect(await save()).toEqual({...SENT, running: {...SENT.running, dryRun: true}});
      expect(control('Grimmory to Moon+').checked).toBe(true);
      expect(control('Dry run').checked).toBe(true);
      expect(question()).toBeNull();
    });

    it('goes on', async () => {
      await show(SENDING);
      control('Grimmory to Moon+').click();
      await refuseUntilConfirmed(44);

      await choose('Sync for real');

      expect(await save(SAVE_CONFIRMED)).toEqual(SENT);
      expect(control('Grimmory to Moon+').checked).toBe(true);
      expect(control('Dry run').checked).toBe(false);
    });

    it('saves nothing when it is cancelled, and can be asked again', async () => {
      await show(SENDING);
      control('Grimmory to Moon+').click();
      await refuseUntilConfirmed(44);

      await choose('Cancel');
      await answer();

      expect(question()).toBeNull();
      expect(control('Grimmory to Moon+').checked).toBe(false);
      control('Grimmory to Moon+').click();
      expect(await refuseUntilConfirmed(44)).toEqual(SENT);
      expect(question()).not.toBeNull();
    });

    it('asks once about two that were flipped right after each other', async () => {
      await show(SENDING);
      control('Grimmory to Moon+').click();
      await flushQueryAsync(2);
      control('Delete in Moon+').click();
      await refuseUntilConfirmed(44);
      expect(question()).toBeNull();
      expect(control('Grimmory to Moon+').checked).toBe(true);
      await refuseUntilConfirmed(44);

      expect(document.querySelectorAll('[role=alertdialog]')).toHaveLength(1);
      await choose('Sync for real');

      expect(await save(SAVE_CONFIRMED)).toEqual({...SENT, highlights: {...SENT.highlights, deleteInMoon: true}});
    });

    it('keeps what was changed while the question was open', async () => {
      await show(SENDING);
      control('Grimmory to Moon+').click();
      await flushQueryAsync(2);
      type('Wait before opening a book', '5');
      await refuseUntilConfirmed(44);
      // The question takes the focus away from the field.
      control('Wait before opening a book').dispatchEvent(new Event('blur'));
      expect((await save()).highlights.toMoon).toBe(false);

      await choose('Sync for real');

      expect(await save(SAVE_CONFIRMED)).toEqual({...SENT, running: {...SENT.running, pullWaitSeconds: 5}});
    });

    it('keeps what is typed in the connection until that is confirmed', async () => {
      await show(SENT);
      type('Drive folder', 'folder2');
      await flushQueryAsync();

      button('Save connection').click();
      await refuseUntilConfirmed(44);
      await choose('Cancel');
      expect(control('Drive folder').value).toBe('folder2');
      expect(button('Save connection').disabled).toBe(false);

      button('Save connection').click();
      await refuseUntilConfirmed(44);
      await choose('Sync for real');
      expect((await save(SAVE_CONFIRMED)).connection.driveFolderId).toBe('folder2');
      expect(button('Save connection').disabled).toBe(true);
    });

    it('takes the question away with the page', async () => {
      await show(SENDING);
      control('Grimmory to Moon+').click();
      await refuseUntilConfirmed(44);

      fixture.destroy();
      await flushQueryAsync(2);

      expect(question()).toBeNull();
    });
  });

  it('tests what is typed without saving it', async () => {
    await show(CONNECTED);
    type('Drive folder', 'folder2');

    const request = await test();
    expect(request.request.body).toEqual({enabled: false, linkedUserId: 7, driveFolderId: 'folder2', serviceAccountFile: null});
    request.flush({
      account: 'sync@example.com',
      folder: {folderName: 'Books', writable: false, positionFiles: 12, notesFiles: 4},
      problem: null,
    } satisfies MoonConnectionTestResult);
    await answer();

    expect(text()).toContain('Connected to "Books" as sync@example.com: 12 position files, 4 highlight files.');
    expect(text()).toContain('sync@example.com can only view this folder.');
  });

  it.each([
    ['CREDENTIALS_NOT_FOUND', "The server can't read the key file."],
    ['CREDENTIALS_INVALID', "The file isn't the key of a Google service account."],
    ['FOLDER_NOT_SHARED', "The service account can't see this folder."],
  ] as const)('says what is wrong when the test finds %s', async (problem, message) => {
    await show(CONNECTED);

    (await test()).flush({account: null, folder: null, problem} satisfies MoonConnectionTestResult);
    await answer();

    expect(text()).toContain(message);
    expect(text()).not.toContain('The service account is');
  });

  it('shows a test only for the connection that was tested', async () => {
    await show(CONNECTED);
    (await test()).flush({account: 'sync@example.com', folder: null, problem: 'FOLDER_NOT_SHARED'} satisfies MoonConnectionTestResult);
    await answer();
    expect(text()).toContain('sync@example.com');

    type('Drive folder', 'folder2');
    await flushQueryAsync();

    expect(text()).not.toContain('sync@example.com');
  });

  it('keeps what is typed when saving it is refused, and shows what was stored when it is not', async () => {
    await show(CONNECTED);
    type('Drive folder', 'https://drive.google.com/drive/folders/folder2');
    type('Service account key file', '/run/new.json');
    await flushQueryAsync();

    button('Save connection').click();
    await flushQueryAsync(2);
    http.expectOne(SAVE).flush({message: 'no'}, {status: 400, statusText: 'Bad Request'});
    await answer();
    expect(control('Drive folder').value).toBe('https://drive.google.com/drive/folders/folder2');
    expect(control('Service account key file').value).toBe('/run/new.json');

    button('Save connection').click();
    await flushQueryAsync(2);
    stored = {...CONNECTED, connection: {...CONNECTED.connection, driveFolderId: 'folder2', serviceAccountFile: '/run/new.json'}};
    http.expectOne(SAVE).flush({settings: stored, defaultServiceAccountFile: null, booksToConfirm: null});
    await answer();
    expect(control('Drive folder').value).toBe('folder2');
    expect(button('Save connection').disabled).toBe(true);
  });

  it('shows the connection that was stored also when a switch is flipped right after', async () => {
    await show(CONNECTED);
    type('Drive folder', 'https://drive.google.com/drive/folders/folder2');
    await flushQueryAsync();
    button('Save connection').click();
    await flushQueryAsync(2);
    stored = {...CONNECTED, connection: {...CONNECTED.connection, driveFolderId: 'folder2'}};
    http.expectOne(SAVE).flush({settings: stored, defaultServiceAccountFile: null, booksToConfirm: null});
    await flushQueryAsync(2);
    http.expectOne({method: 'GET', url: `${URL}/settings`}).flush({settings: stored, defaultServiceAccountFile: null, booksToConfirm: null});
    await flushQueryAsync(2);

    control('Dry run').click();
    await answer();
    expect((await save()).connection.driveFolderId).toBe('folder2');

    expect(control('Drive folder').value).toBe('folder2');
    expect(button('Save connection').disabled).toBe(true);
  });

  it('names the account the folder must be shared with when the test fails', async () => {
    await show(CONNECTED);

    (await test()).flush({account: 'sync@example.com', folder: null, problem: 'FOLDER_NOT_SHARED'} satisfies MoonConnectionTestResult);
    await answer();

    expect(text()).toContain('The service account is sync@example.com.');
  });

  it('lists the linked books and those of Moon+ that are not', async () => {
    stored = {...CONNECTED, connection: {...CONNECTED.connection, enabled: true}};
    fixture = TestBed.createComponent(MoonSyncSettingsComponent);
    await answer({
      linked: [{
        bookId: 3, bookTitle: 'Dune', bookFileId: 30, fileName: 'Dune.epub', state: 'LINKED', moonFileName: 'Dune_1.epub',
        matchedAt: '2026-12-23T10:00:00Z', synced: true, outdatedHighlights: 0,
      }],
      unlinked: [{moonFileName: 'Emma.epub', reason: 'AMBIGUOUS'}, {moonFileName: 'New.epub', reason: null}],
      problem: null,
      linking: false,
      spareFiles: null,
    });

    expect(element().querySelector('a[href="/book/3"]')?.textContent).toBe('Dune');
    expect(element().querySelector('a[href="/book/3/moon-sync"]')?.getAttribute('aria-label')).toBe('Inspect the sync of Dune');
    expect(text()).toContain('Dune_1.epub');
    expect(text()).toContain('Several books have a file with this name, or would get it when Moon+ downloads them from Grimmory\'s catalog (OPDS), by title and author and without special characters.');
    expect(text()).toContain('Not checked. To check it, press Sync all.');
  });

  it('asks again while books are still being linked', async () => {
    stored = {...CONNECTED, connection: {...CONNECTED.connection, enabled: true}};
    fixture = TestBed.createComponent(MoonSyncSettingsComponent);
    await answer({...NO_LINKS, linking: true});
    expect(text()).toContain("Linking Moon+'s books…");

    await vi.waitFor(async () => {
      await answer({...NO_LINKS, unlinked: [{moonFileName: 'Emma.epub', reason: 'AMBIGUOUS'}]});
      expect(text()).toContain('Emma.epub');
    }, {timeout: 10000, interval: 100});
    expect(text()).not.toContain("Linking Moon+'s books…");
  });

  it('reads the history again once books are linked, as linking adds to it', async () => {
    stored = {...CONNECTED, connection: {...CONNECTED.connection, enabled: true}};
    fixture = TestBed.createComponent(MoonSyncSettingsComponent);
    await answer({...NO_LINKS, linking: true});
    expect(text()).not.toContain('Dune_2.epub');

    void TestBed.inject(QueryClient).invalidateQueries({queryKey: moonSyncQueryKeys.overview()});
    await answer(NO_LINKS, [OTHER_COPY]);

    expect(text()).toContain('Dune_2.epub');
  });

  it('still shows what sync did after it was turned off', async () => {
    await show(CONNECTED);

    expect(text()).toContain('Sync history');
    expect(text()).not.toContain('Linked books');
  });

  async function test(): Promise<TestRequest> {
    button('Test connection').click();
    await flushQueryAsync(2);
    return http.expectOne({method: 'POST', url: `${URL}/connection-test`});
  }
});

function open(request: TestRequest): boolean {
  return !request.cancelled;
}
