import {provideZonelessChangeDetection, signal} from '@angular/core';
import {type ComponentFixture, TestBed} from '@angular/core/testing';
import {ActivatedRoute, convertToParamMap, Router} from '@angular/router';
import type {AnnotationTransferItem} from '@embedpdf/snippet';
import {MessageService} from '@openng/optimus-ui/api';
import {QueryClient} from '@tanstack/angular-query';
import {of, Subject, throwError} from 'rxjs';
import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest';

import {getTranslocoModule} from '../../../core/testing/transloco-testing';
import {AuthService} from '../../../shared/service/auth.service';
import {CacheStorageService} from '../../../shared/service/cache-storage.service';
import {LocalSettingsService} from '../../../shared/service/local-settings.service';
import {PageTitleService} from '../../../shared/service/page-title.service';
import {PdfAnnotationService} from '../../../shared/service/pdf-annotation.service';
import {ReadingSessionService} from '../../../shared/service/reading-session.service';
import {WakeLockService} from '../../../shared/service/wake-lock.service';
import {BookService} from '../../book/service/book.service';
import {moonSyncQueryKeys} from '../../moon-sync/data/moon-sync-query-keys';
import {MoonReaderService} from '../../moon-sync/reader/moon-reader.service';
import {UserService} from '../../settings/user-management/user.service';
import {PdfReaderComponent} from './pdf-reader.component';
import {EmbedPdfBookService} from './services/embedpdf-book.service';
import {PdfBookmarkService} from './services/pdf-bookmark.service';

const item = (id: string, contents = '') => ({annotation: {id, type: 9, pageIndex: 0, opacity: 0.4, contents}}) as unknown as AnnotationTransferItem;
const stored = (...items: AnnotationTransferItem[]) => JSON.stringify({format: 'embedpdf', version: 1, annotations: items});

/** What the PDF reader saves of its annotations: only what was done in it, as a sync or another tab can have changed others meanwhile. */
describe('PdfReaderComponent saving annotations', () => {
  let fixture: ComponentFixture<PdfReaderComponent>;
  let shown: AnnotationTransferItem[];
  let inDatabase: string | null;
  let isReachable: boolean;
  let highlightsChanged$: Subject<void>;
  let annotationEvent$: Subject<unknown>;
  let answers: {ok: boolean; status: number}[];
  const fetchMock = vi.fn((url: string, _request?: RequestInit) =>
    Promise.resolve(url.includes('/pdf-annotations/') ? answers.shift() ?? {ok: true, status: 204} : {ok: true, status: 200, blob: () => Promise.resolve(new Blob())}));

  beforeEach(() => {
    answers = [];
    isReachable = true;
    highlightsChanged$ = new Subject();
    shown = [];
    annotationEvent$ = new Subject();
    vi.stubGlobal('fetch', fetchMock);
    vi.stubGlobal('matchMedia', () => ({
      matches: false, addListener: vi.fn(), removeListener: vi.fn(), addEventListener: vi.fn(), removeEventListener: vi.fn(),
    }));
    vi.spyOn(URL, 'createObjectURL').mockReturnValue('blob:pdf');
    vi.spyOn(URL, 'revokeObjectURL').mockImplementation(() => undefined);
    vi.spyOn(console, 'info').mockImplementation(() => undefined);
    vi.spyOn(console, 'error').mockImplementation(() => undefined);
  });

  afterEach(() => {
    TestBed.resetTestingModule();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
    vi.clearAllMocks();
  });

  const invalidateQueries = vi.fn(() => Promise.resolve());

  const settle = async () => {
    for (let turn = 0; turn < 6; turn++) {
      await new Promise(resolve => setTimeout(resolve));
      await fixture.whenStable();
    }
  };

  async function open(data: string | null): Promise<void> {
    inDatabase = data;
    const documentOpened$ = new Subject<{pageCount: number}>();
    const layoutReady$ = new Subject<void>();
    const viewer = {
      pageChange$: new Subject(), annotationEvent$, documentOpened$, layoutReady$, totalPages: 9, init: vi.fn(() => Promise.resolve()), destroy: vi.fn(),
      setScrollLayout: vi.fn(), setPanMode: vi.fn(), setZoomLevel: vi.fn(), setSpreadMode: vi.fn(), setLocale: vi.fn(), setActiveTool: vi.fn(), scrollToPage: vi.fn(),
      getOutline: () => Promise.resolve([]), exportAnnotations: () => Promise.resolve(shown),
      // As EmbedPDF, which tells of these at once.
      updateAnnotation: (_page: number, _id: string, annotation: AnnotationTransferItem['annotation']) => { update({annotation}); },
      deleteAnnotation: (_page: number, id: string) => { remove(id); },
      importAnnotations: (items: AnnotationTransferItem[]) => {
        shown = [...shown, ...items];
        // As EmbedPDF does for each, once its worker has put them into the PDF.
        setTimeout(() => items.forEach(({annotation}) => annotationEvent$.next({type: 'create', annotation, committed: true})));
        return Promise.resolve();
      },
    };
    TestBed.configureTestingModule({
      imports: [PdfReaderComponent, getTranslocoModule()],
      providers: [
        provideZonelessChangeDetection(),
        {provide: QueryClient, useValue: {invalidateQueries}},
        {provide: ActivatedRoute, useValue: {paramMap: of(convertToParamMap({bookId: '3'})), snapshot: {queryParamMap: convertToParamMap({})}}},
        {provide: Router, useValue: {navigate: vi.fn()}},
        {provide: BookService, useValue: {
          fetchFreshBookDetail: () => Promise.resolve({id: 3, primaryFile: {id: 30}}), getBookSetting: () => of({}), savePdfProgress: () => of(undefined),
        }},
        {provide: UserService, useValue: {getMyself: () => of({
          userSettings: {perBookSetting: {pdf: 'Global'}, pdfReaderSetting: {}}, permissions: {canDownload: true, admin: false},
        })}},
        {provide: AuthService, useValue: {getInternalAccessToken: () => null}},
        {provide: MessageService, useValue: {add: vi.fn()}},
        {provide: PageTitleService, useValue: {setBookPageTitle: vi.fn()}},
        {provide: ReadingSessionService, useValue: {startSession: vi.fn(), updateProgress: vi.fn(), endSession: vi.fn(), isSessionActive: () => false}},
        {provide: PdfAnnotationService, useValue: {getAnnotations: () => isReachable ? of(inDatabase === null ? null : {data: inDatabase}) : throwError(() => new Error('unreachable'))}},
        {provide: CacheStorageService, useValue: {}},
        {provide: LocalSettingsService, useValue: {get: () => ({cacheStorageEnabled: false})}},
        {provide: WakeLockService, useValue: {enable: vi.fn(), disable: vi.fn()}},
      ],
    }).overrideComponent(PdfReaderComponent, {
      remove: {providers: [EmbedPdfBookService, MoonReaderService, PdfBookmarkService]},
      add: {providers: [
        {provide: EmbedPdfBookService, useValue: viewer},
        {provide: MoonReaderService, useValue: {
          offer: signal(null), isJumping: signal(false), lateJumps$: new Subject(), highlightsChanged$, look: vi.fn(), placeToOpen: () => Promise.resolve(null), opened: () => Promise.resolve(),
        }},
        {provide: PdfBookmarkService, useValue: {initialize: vi.fn(), loadBookmarks: () => of([]), reset: vi.fn(), isPageBookmarked: () => false}},
      ]},
    });
    fixture = TestBed.createComponent(PdfReaderComponent);
    await settle();
    documentOpened$.next({pageCount: 9});
    layoutReady$.next();
    await settle();
  }

  function create(made: AnnotationTransferItem): void {
    shown = [...shown, made];
    annotationEvent$.next({type: 'create', annotation: made.annotation, committed: false});
  }

  function update(changed: AnnotationTransferItem): void {
    shown = shown.map(each => each.annotation.id === changed.annotation.id ? changed : each);
    annotationEvent$.next({type: 'update', annotation: changed.annotation});
  }

  function remove(id: string): void {
    annotationEvent$.next({type: 'delete', annotation: shown.find(each => each.annotation.id === id)?.annotation});
    shown = shown.filter(each => each.annotation.id !== id);
  }

  const close = async () => {
    vi.spyOn(window.history, 'back').mockImplementation(() => undefined);
    await fixture.componentInstance.closeReader();
  };

  const saves = () => fetchMock.mock.calls.filter(([url]) => url.includes('/pdf-annotations/'))
    .map(([, request]) => ({method: request?.method, keepalive: request?.keepalive, body: JSON.parse(request?.body as string) as unknown}));

  it('saves what was done, and not the annotations that it only loaded', async () => {
    await open(stored(item('a'), item('b'), item('c')));
    create(item('new'));
    update(item('b', 'edited'));
    remove('c');
    await close();

    expect(saves()).toEqual([{method: 'PATCH', keepalive: false, body: {created: [item('new')], updated: [item('b', 'edited')], deleted: ['c']}}]);
    expect(invalidateQueries, 'whether the phone has them').toHaveBeenCalledWith({queryKey: moonSyncQueryKeys.bookLinks(3)});
  });

  it('saves nothing when nothing was done', async () => {
    await open(stored(item('a')));
    await close();
    fixture.destroy();

    expect(saves()).toEqual([]);
  });

  it('shows what a sync did meanwhile, without saving that, and keeps what was done here', async () => {
    await open(stored(item('a'), item('b'), item('gone there')));
    create(item('mine'));
    update(item('b', 'changed here'));
    inDatabase = stored(item('a', 'changed on the phone'), item('from the phone'), item('b', 'changed there, too'));
    highlightsChanged$.next();
    await settle();

    expect(shown).toEqual([item('a', 'changed on the phone'), item('b', 'changed here'), item('mine'), item('from the phone')]);
    await close();
    fixture.destroy();
    expect(saves()).toEqual([{method: 'PATCH', keepalive: false, body: {created: [item('mine')], updated: [item('b', 'changed here')], deleted: []}}]);
  });

  it('saves what is done while it gets the others from the viewer', async () => {
    await open(null);
    create(item('first'));
    const closing = close();
    create(item('second'));
    await closing;
    fixture.destroy();

    const created = saves().flatMap(({body}) => (body as {created: AnnotationTransferItem[]}).created.map(each => each.annotation.id));
    expect(created).toContain('first');
    expect(created).toContain('second');
  });

  it('saves again what couldn\'t be saved when it goes away', async () => {
    await open(null);
    answers = [{ok: false, status: 500}];
    create(item('new'));
    await close();
    fixture.destroy();

    const body = {created: [item('new')], updated: [], deleted: []};
    expect(saves()).toEqual([{method: 'PATCH', keepalive: false, body}, {method: 'PATCH', keepalive: true, body}]);
  });

  it('never replaces annotations that it couldn\'t load', async () => {
    isReachable = false;
    await open(null);
    answers = [{ok: false, status: 409}, {ok: false, status: 409}];
    create(item('new'));
    await close();
    fixture.destroy();

    expect(saves().map(({method}) => method)).toEqual(['PATCH', 'PATCH']);
  });

  it('replaces annotations in the old format as a whole, and then saves changes', async () => {
    await open(JSON.stringify([{annotationType: 9, rect: [1, 2, 3, 4], pageIndex: 0}]));
    create(item('new'));
    await close();
    update(item('new', 'edited'));
    fixture.destroy();

    const [first, second] = saves();
    expect(first.method).toBe('PUT');
    expect((JSON.parse((first.body as {data: string}).data) as {annotations: unknown[]}).annotations).toHaveLength(2);
    expect(second).toEqual({method: 'PATCH', keepalive: true, body: {created: [], updated: [expect.anything()], deleted: []}});
  });
});
