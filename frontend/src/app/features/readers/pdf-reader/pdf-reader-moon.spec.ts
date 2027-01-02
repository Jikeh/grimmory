import {Component, input, output, provideZonelessChangeDetection, signal} from '@angular/core';
import {type ComponentFixture, TestBed} from '@angular/core/testing';
import {ActivatedRoute, convertToParamMap, Router} from '@angular/router';
import {MessageService} from '@openng/optimus-ui/api';
import {QueryClient} from '@tanstack/angular-query';
import {NEVER, of, Subject} from 'rxjs';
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
import type {MoonReaderOpening, MoonReaderPlace, ReaderPlace} from '../../moon-sync/data/moon-sync.models';
import {MoonJumpPromptComponent} from '../../moon-sync/reader/moon-jump-prompt.component';
import {MoonReaderService, type ReaderSaving} from '../../moon-sync/reader/moon-reader.service';
import {UserService} from '../../settings/user-management/user.service';
import {PdfReaderComponent} from './pdf-reader.component';
import {EmbedPdfBookService} from './services/embedpdf-book.service';
import {PdfBookmarkService} from './services/pdf-bookmark.service';

const PAGES = 338;
const OFFER: MoonReaderPlace = {
  undone: false, ask: true, moonPlace: '99', cfi: null, page: 100, percent: 29.6, chapter: null, readAt: '2026-12-25T10:00:00Z', skipped: null,
  grimmoryPercent: 6.8, readerPlaceKept: true, sentToMoon: true, pagesSentToMoon: true, dryRun: false,
};

@Component({selector: 'app-moon-jump-prompt', template: ''})
class PromptStubComponent {
  readonly place = input.required<MoonReaderPlace>();
  readonly grimmoryPercent = input.required<number>();
  readonly shownPage = input<number | null>(null);
  readonly jumping = input(false);
  readonly jump = output();
  readonly stay = output();
  readonly later = output();
}

/** The PDF reader's part in opening a book where Moon+ is. When it is asked about is {@link MoonReaderService}'s. */
describe('PdfReaderComponent with Moon+', () => {
  let fixture: ComponentFixture<PdfReaderComponent>;
  let answer: (place: ReaderPlace | null) => void;
  let saving: ReaderSaving;
  const fetchMock = vi.fn((..._request: unknown[]) => Promise.resolve({ok: true, blob: () => Promise.resolve(new Blob())}));

  const savePdfProgress = vi.fn((..._page: unknown[]) => of(undefined));
  const moon = {
    offer: signal<MoonReaderPlace | null>(null), isJumping: signal(false), lateJumps$: new Subject<ReaderPlace>(), highlightsChanged$: new Subject<void>(),
    look: vi.fn((_file: unknown, _opening: unknown, readerSaving: ReaderSaving) => {
      saving = readerSaving;
    }),
    placeToOpen: vi.fn(() => new Promise<ReaderPlace | null>(resolve => {
      answer = resolve;
    })),
    opened: vi.fn((_current: () => MoonReaderOpening | null) => Promise.resolve()), jump: vi.fn(), stay: vi.fn(), decideLater: vi.fn(),
  };
  let viewer: ReturnType<typeof makeViewer>;

  function makeViewer() {
    const pageChange$ = new Subject<{pageNumber: number; totalPages: number}>();
    return {
      pageChange$, annotationEvent$: new Subject(), documentOpened$: new Subject<{pageCount: number}>(), layoutReady$: new Subject<void>(),
      totalPages: PAGES,
      init: vi.fn(() => Promise.resolve()), destroy: vi.fn(), setScrollLayout: vi.fn(), setPanMode: vi.fn(), setZoomLevel: vi.fn(), setSpreadMode: vi.fn(),
      setLocale: vi.fn(), setActiveTool: vi.fn(), getOutline: () => Promise.resolve([]), exportAnnotations: () => Promise.resolve([]),
      scrollToPage: vi.fn((pageNumber: number) => queueMicrotask(() => pageChange$.next({pageNumber, totalPages: PAGES}))),
    };
  }

  beforeEach(() => {
    vi.stubGlobal('fetch', fetchMock);
    vi.stubGlobal('matchMedia', () => ({matches: false}));
    vi.spyOn(URL, 'createObjectURL').mockReturnValue('blob:pdf');
    vi.spyOn(URL, 'revokeObjectURL').mockImplementation(() => undefined);
    vi.spyOn(console, 'info').mockImplementation(() => undefined);
    viewer = makeViewer();
  });

  afterEach(() => {
    TestBed.resetTestingModule();
    moon.offer.set(null);
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
    vi.clearAllMocks();
  });

  const settle = async () => {
    for (let turn = 0; turn < 5; turn++) {
      await new Promise(resolve => setTimeout(resolve));
      await fixture.whenStable();
    }
  };

  async function open(pdfProgress?: {page: number | null; percentage: number; percentageInFile?: number}): Promise<void> {
    TestBed.configureTestingModule({
      imports: [PdfReaderComponent, getTranslocoModule()],
      providers: [
        provideZonelessChangeDetection(),
        {provide: QueryClient, useValue: {invalidateQueries: vi.fn()}},
        {provide: ActivatedRoute, useValue: {paramMap: of(convertToParamMap({bookId: '3'})), snapshot: {queryParamMap: convertToParamMap({})}}},
        {provide: Router, useValue: {navigate: vi.fn()}},
        {provide: BookService, useValue: {
          fetchFreshBookDetail: () => Promise.resolve({id: 3, primaryFile: {id: 30}, pdfProgress}), getBookSetting: () => of({}), savePdfProgress,
        }},
        {provide: UserService, useValue: {getMyself: () => of({
          userSettings: {perBookSetting: {pdf: 'Global'}, pdfReaderSetting: {}}, permissions: {canDownload: true, admin: false},
        })}},
        {provide: AuthService, useValue: {getInternalAccessToken: () => null}},
        {provide: MessageService, useValue: {add: vi.fn()}},
        {provide: PageTitleService, useValue: {setBookPageTitle: vi.fn()}},
        {provide: ReadingSessionService, useValue: {startSession: vi.fn(), updateProgress: vi.fn(), endSession: vi.fn(), isSessionActive: () => false}},
        {provide: PdfAnnotationService, useValue: {getAnnotations: () => of(null)}},
        {provide: CacheStorageService, useValue: {}},
        {provide: LocalSettingsService, useValue: {get: () => ({cacheStorageEnabled: false})}},
        {provide: WakeLockService, useValue: {enable: vi.fn(), disable: vi.fn()}},
      ],
    }).overrideComponent(PdfReaderComponent, {
      remove: {imports: [MoonJumpPromptComponent], providers: [EmbedPdfBookService, MoonReaderService, PdfBookmarkService]},
      add: {imports: [PromptStubComponent], providers: [
        {provide: EmbedPdfBookService, useValue: viewer},
        {provide: MoonReaderService, useValue: moon},
        {provide: PdfBookmarkService, useValue: {initialize: vi.fn(), loadBookmarks: () => of([]), reset: vi.fn(), isPageBookmarked: () => false}},
      ]},
    });
    fixture = TestBed.createComponent(PdfReaderComponent);
    await settle();
  }

  /** As the viewer does with a PDF. */
  async function load(): Promise<void> {
    viewer.documentOpened$.next({pageCount: PAGES});
    viewer.layoutReady$.next();
    await settle();
  }

  const saved = () => savePdfProgress.mock.calls.map(([, page, percentage]) => [page, percentage]);
  /** The page saved while the reader closes. */
  const savedOnClose = () => fetchMock.mock.calls.filter(([url]) => String(url).endsWith('/books/progress'))
    .map(([, request]) => (JSON.parse((request as {body: string}).body) as {pdfProgress: unknown}).pdfProgress);

  it('looks for Moon+\'s place by the page that it opens', async () => {
    await open({page: 23, percentage: 6.8});

    expect(moon.look).toHaveBeenCalledWith({bookId: 3, bookFileId: 30}, {cfi: null, page: 23, percentage: 6.8}, expect.anything());
    expect(viewer.init, 'not before there is an answer').not.toHaveBeenCalled();
  });

  it('opens its own page', async () => {
    await open({page: 23, percentage: 6.8});
    answer(null);
    await settle();
    await load();

    expect(viewer.scrollToPage).toHaveBeenCalledWith(23, 'instant');
    expect(saved()).toEqual([[23, 6.8]]);
    expect(moon.opened).toHaveBeenCalledOnce();
  });

  it('opens the page where Moon+ is', async () => {
    await open({page: 23, percentage: 6.8});
    answer({cfi: null, page: 100, percent: 29.6});
    await settle();
    await load();

    expect(viewer.scrollToPage).toHaveBeenCalledWith(100, 'instant');
    expect(saved()).toEqual([[100, 29.6]]);
  });

  it.each([
    ['its own', {page: null, percentage: 80, percentageInFile: 6.8}, null, 23],
    ['Moon+\'s', {page: 1, percentage: 0.3}, {cfi: null, page: null, percent: 29.6}, 100],
  ])('opens the page that a percentage comes to when only that is known: %s', async (_, own, place, page) => {
    await open(own);
    answer(place);
    await settle();
    await load();

    expect(viewer.scrollToPage).toHaveBeenCalledWith(page, 'instant');
  });

  it.each([
    ['nor another file of the book', undefined],
    ['but another file of the book', {page: null, percentage: 80}],
  ])('opens a PDF that nobody read at its first page: %s', async (_, progress) => {
    await open(progress);
    expect(moon.look).toHaveBeenCalledWith(expect.anything(), {cfi: null, page: null, percentage: null}, expect.anything());
    answer(null);
    await settle();
    await load();

    expect(viewer.scrollToPage).not.toHaveBeenCalled();
    expect(saved()).toEqual([[1, 0.3]]);
  });

  it('takes no page of the viewer\'s for one that was read before someone moves it', async () => {
    await open({page: 23, percentage: 6.8});
    answer(null);
    await settle();
    await load();
    const viewerIsOn = async (pageNumber: number) => {
      viewer.pageChange$.next({pageNumber, totalPages: PAGES});
      await new Promise(resolve => setTimeout(resolve, 150));
    };

    await viewerIsOn(24);
    expect(saved()).toEqual([[23, 6.8]]);

    window.dispatchEvent(new Event('wheel'));
    await viewerIsOn(25);
    expect(saved().at(-1)).toEqual([25, 7.4]);

    moon.lateJumps$.next({cfi: null, page: 100, percent: 29.6});
    await viewerIsOn(101);
    expect(saved().at(-1)).toEqual([100, 29.6]);
  });

  it('goes to a place that came late', async () => {
    await open({page: 23, percentage: 6.8});
    answer(null);
    await settle();
    await load();

    moon.lateJumps$.next({cfi: null, page: 100, percent: 29.6});
    await settle();

    expect(viewer.scrollToPage).toHaveBeenLastCalledWith(100, 'instant');
    expect(saved().at(-1)).toEqual([100, 29.6]);
  });

  it('saves only pages that someone turns to while Moon+\'s place is still to come', async () => {
    await open({page: 23, percentage: 6.8});
    saving.hold();
    answer(null);
    await settle();
    await load();
    expect(saved()).toEqual([]);
    expect(saving.holdOpenedOnly()).toBe(true);

    fixture.componentInstance.onPageChange(24);
    expect(saved()).toEqual([[24, 7.1]]);
  });

  it('says where it is, for when Moon+ is looked at again', async () => {
    await open({page: 23, percentage: 6.8});
    answer(null);
    await settle();
    await load();
    const [current] = moon.opened.mock.calls[0];

    fixture.componentInstance.onPageChange(24);

    expect(current()).toEqual({cfi: null, page: 24, percentage: 7.1});
  });

  it('takes a page that it was sent to for one that nobody turned to', async () => {
    await open({page: 23, percentage: 6.8});
    answer(null);
    await settle();
    await load();
    saving.leave();

    moon.lateJumps$.next({cfi: null, page: 100, percent: 29.6});
    await settle();

    expect(saving.holdOpenedOnly()).toBe(true);
    expect(saved()).toEqual([[23, 6.8]]);
    await saving.releaseAndSaveAgain();
    expect(saved().at(-1)).toEqual([100, 29.6]);
  });

  it('saves nothing when it closes before the book is open, or while the opened page is held back', async () => {
    await open({page: 23, percentage: 6.8});
    fixture.destroy();
    expect(savedOnClose()).toEqual([]);

    TestBed.resetTestingModule();
    viewer = makeViewer();
    await open({page: 23, percentage: 6.8});
    saving.hold();
    answer(null);
    await settle();
    await load();
    fixture.destroy();
    expect(savedOnClose()).toEqual([]);

    TestBed.resetTestingModule();
    viewer = makeViewer();
    await open({page: 23, percentage: 6.8});
    answer(null);
    await settle();
    await load();
    fixture.destroy();
    expect(savedOnClose(), 'it was saved, and Grimmory can be elsewhere since').toEqual([]);
  });

  it('saves no page when it closes that it only went back to after an undo', async () => {
    await open({page: 23, percentage: 6.8});
    answer(null);
    await settle();
    await load();
    saving.leave();
    moon.lateJumps$.next({cfi: null, page: 5, percent: 1.5});
    saving.holdOpenedOnly();

    fixture.destroy();

    expect(savedOnClose()).toEqual([]);
  });

  it('saves a page when it closes that couldn\'t be saved before', async () => {
    await open({page: 23, percentage: 6.8});
    answer(null);
    await settle();
    await load();
    savePdfProgress.mockReturnValueOnce(NEVER);
    fixture.componentInstance.onPageChange(24);

    fixture.destroy();

    expect(savedOnClose()).toEqual([{page: 24, percentage: 7.1}]);
  });

  it('writes nothing over what was read since, when Moon+\'s answer comes after it was closed', async () => {
    await open({page: 23, percentage: 6.8});
    saving.hold();
    answer(null);
    await settle();
    await load();
    fixture.destroy();

    saving.release({saveShown: true});

    expect(saved()).toEqual([]);
  });

  it('takes no page of the viewer\'s for one that was read after a click in the toolbar', async () => {
    await open({page: 23, percentage: 6.8});
    answer(null);
    await settle();
    await load();

    const clickInToolbar = () => (fixture.nativeElement as HTMLElement).querySelector('.pdf-header-toolbar button')
      ?.dispatchEvent(new Event('pointerdown', {bubbles: true}));
    const settledPage = () => new Promise(resolve => setTimeout(resolve, 150));

    clickInToolbar();
    viewer.pageChange$.next({pageNumber: 24, totalPages: PAGES});
    await settledPage();
    expect(saved()).toEqual([[23, 6.8]]);

    window.dispatchEvent(new Event('wheel'));
    viewer.pageChange$.next({pageNumber: 30, totalPages: PAGES});
    clickInToolbar();
    viewer.pageChange$.next({pageNumber: 31, totalPages: PAGES});
    await settledPage();
    expect(saved().map(([page]) => page), 'scrolled to just before').toEqual([23, 30]);
  });

  it('turns from the page that is shown, whichever the viewer names', async () => {
    await open({page: 23, percentage: 6.8});
    answer(null);
    await settle();
    await load();
    viewer.pageChange$.next({pageNumber: 24, totalPages: PAGES});

    fixture.componentInstance.goToPreviousPage();
    expect(viewer.scrollToPage).toHaveBeenLastCalledWith(22, 'smooth');
    fixture.componentInstance.goToNextPage();
    expect(viewer.scrollToPage).toHaveBeenLastCalledWith(23, 'smooth');
    expect(saved().map(([page]) => page)).toEqual([23, 22, 23]);
  });

  it('opens the page to go to when that comes while the viewer is still loading', async () => {
    await open({page: 23, percentage: 6.8});
    answer(null);
    await settle();
    viewer.documentOpened$.next({pageCount: PAGES});

    moon.lateJumps$.next({cfi: null, page: 100, percent: 29.6});
    expect(saved()).toEqual([]);
    viewer.layoutReady$.next();
    await settle();

    expect(viewer.scrollToPage.mock.calls).toEqual([[100, 'instant']]);
    expect(saved()).toEqual([[100, 29.6]]);
  });

  it('shows the question with the page it opens, and leaves its own keys alone meanwhile', async () => {
    await open({page: 23, percentage: 6.8});
    moon.offer.set(OFFER);
    await settle();

    const prompt = fixture.debugElement.query(element => element.componentInstance instanceof PromptStubComponent).componentInstance as PromptStubComponent;
    expect([prompt.shownPage(), prompt.grimmoryPercent()]).toEqual([23, 6.8]);
    const close = vi.spyOn(fixture.componentInstance, 'closeReader').mockResolvedValue();
    document.dispatchEvent(new KeyboardEvent('keydown', {key: 'x'}));
    expect(close).not.toHaveBeenCalled();

    prompt.jump.emit();
    expect(moon.jump).toHaveBeenCalledWith(null);
    moon.offer.set(null);
    document.dispatchEvent(new KeyboardEvent('keydown', {key: 'x'}));
    expect(close).toHaveBeenCalledOnce();
  });
});
