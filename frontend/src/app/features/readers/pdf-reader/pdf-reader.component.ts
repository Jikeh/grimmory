import { ChangeDetectionStrategy, Component, ElementRef, HostListener, inject, Injector, NgZone, OnDestroy, OnInit, afterNextRender, viewChild, DestroyRef, signal, computed } from '@angular/core';
import { CommonModule } from '@angular/common';
import { ActivatedRoute, Router } from '@angular/router';
import { PageTitleService } from "../../../shared/service/page-title.service";
import { BookService } from '../../book/service/book.service';
import { firstValueFrom, forkJoin, from, Observable, of, Subject } from "rxjs";
import { debounceTime, distinctUntilChanged, filter, map, switchMap, take } from 'rxjs/operators';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { BookSetting } from '../../book/model/book.model';
import { UserService } from '../../settings/user-management/user.service';
import { AuthService } from '../../../shared/service/auth.service';
import { API_CONFIG } from '../../../core/config/api-config';
import { PdfAnnotationService } from '../../../shared/service/pdf-annotation.service';
import { ReaderIconComponent } from '../../readers/ebook-reader/shared/icon.component';
import { BookMark } from '../../../shared/service/book-mark.service';
import { EmbedPdfBookService, PDF_PAGE_COLOR, PdfOutlineItem, PdfScrollLayout } from './services/embedpdf-book.service';
import type { AnnotationTransferItem } from '@embedpdf/snippet';
import { PdfBookmarkService } from './services/pdf-bookmark.service';
import { PdfSidebarComponent, PdfAnnotationListItem } from './components/pdf-sidebar.component';
import { AnnotationChanges, toRequest } from './utils/annotation-changes';
import { isChangeable, looksDifferent, parseStoredAnnotations, serializeAnnotations } from './utils/annotation-converter';
import { pageAt, type PageSpread, percentageOf, turnedPage } from './utils/pdf-page';
import { ViewerMoves } from './utils/viewer-moves';
import { PdfProgressService } from './services/pdf-progress.service';
import type { ReaderPlace } from '../../moon-sync/data/moon-sync.models';
import { MoonJumpPromptComponent } from '../../moon-sync/reader/moon-jump-prompt.component';
import { MoonReaderService } from '../../moon-sync/reader/moon-reader.service';
import { ReaderHeaderFooterVisibilityManager } from '../ebook-reader/shared/visibility.util';
import { isTouchScreen, setupReaderEdges } from '../shared/reader-edges.util';

import { ProgressSpinner } from '@openng/optimus-ui/progressspinner';
import { MessageService } from '@openng/optimus-ui/api';
import { TranslocoService, TranslocoPipe } from '@jsverse/transloco';
import { CacheStorageService } from '../../../shared/service/cache-storage.service'
import { LocalSettingsService } from '../../../shared/service/local-settings.service';
import { ReadingSessionService } from '../../../shared/service/reading-session.service';
import { WakeLockService } from '../../../shared/service/wake-lock.service';
import { QueryClient } from '@tanstack/angular-query';
import { moonSyncQueryKeys } from '../../moon-sync/data/moon-sync-query-keys';
import { Location } from '@angular/common';
import { FormsModule } from '@angular/forms';

type EmbedPdfMessage =
  | { type: 'ready' }
  | { type: 'documentOpened'; pageCount?: number }
  | { type: 'documentError'; error: string }
  | { type: 'saved'; buffer?: ArrayBuffer }
  | { type: 'saveError'; error: string }
  | { type: 'pageChange'; pageNumber: number; totalPages: number }
  | { type: 'layoutChange'; spread?: PageSpread };

/** Of both viewers. What is clicked there changes how pages are shown, not which. */
const TOOLBARS = '.pdf-header-toolbar, .toolbar-overflow-menu, [data-epdf-i="main-toolbar"], [data-epdf-i$="-menu"]';
/** How long closing the reader waits for a save, in milliseconds. */
const SAVE_TIMEOUT = 10_000;

@Component({
  selector: 'app-pdf-reader',
  standalone: true,
  imports: [CommonModule, ProgressSpinner, TranslocoPipe, ReaderIconComponent, FormsModule, PdfSidebarComponent, MoonJumpPromptComponent],
  providers: [EmbedPdfBookService, PdfBookmarkService, PdfProgressService, MoonReaderService],
  templateUrl: './pdf-reader.component.html',
  styleUrl: './pdf-reader.component.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class PdfReaderComponent implements OnInit, OnDestroy {
  private readonly destroyRef = inject(DestroyRef);
  private readonly injector = inject(Injector);
  private readonly queryClient = inject(QueryClient);
  private readonly bookService = inject(BookService);
  private readonly userService = inject(UserService);
  private readonly authService = inject(AuthService);
  private readonly messageService = inject(MessageService);
  private readonly route = inject(ActivatedRoute);
  private readonly pageTitle = inject(PageTitleService);
  private readonly readingSessionService = inject(ReadingSessionService);
  private readonly location = inject(Location);
  private readonly router = inject(Router);
  private readonly pdfAnnotationService = inject(PdfAnnotationService);
  private readonly cacheStorageService = inject(CacheStorageService);
  private readonly localSettingsService = inject(LocalSettingsService);
  private readonly t = inject(TranslocoService);
  private readonly wakeLockService = inject(WakeLockService);
  readonly embedPdfBook = inject(EmbedPdfBookService);
  readonly pdfBookmarkService = inject(PdfBookmarkService);
  private readonly ngZone = inject(NgZone);
  private readonly progress = inject(PdfProgressService);
  protected readonly moonReader = inject(MoonReaderService);

  // --- Template-bound signals ---
  readonly isLoading = signal(true);
  readonly totalPages = signal(0);
  readonly isDarkTheme = signal(true);
  readonly page = signal(1);
  readonly zoom = signal('fit-page');
  readonly bookTitle = signal('');
  readonly isFullscreen = signal(false);
  readonly viewerMode = signal<'book' | 'document'>('book');
  readonly docViewerReady = signal(false);
  readonly isDocViewerInfoVisible = signal(false);
  readonly headerVisible = signal(false);
  readonly footerVisible = signal(false);
  readonly sidebarOpen = signal(false);
  readonly isSearchOpen = signal(false);
  readonly isPanActive = signal(false);
  readonly searchQuery = signal('');
  readonly isToolbarOverflowOpen = signal(false);
  readonly isZoomMenuOpen = signal(false);
  readonly activeAnnotationTool = signal<string | null>(null);
  readonly spreadMode = signal<'none' | 'odd' | 'even'>('none');
  readonly scrollLayout = signal<PdfScrollLayout>('vertical');
  readonly goToPageInput = signal<number | null>(null);
  readonly outline = signal<PdfOutlineItem[]>([]);
  readonly pdfBookmarks = signal<BookMark[]>([]);
  readonly isPhone = signal(false);
  readonly annotationListItems = signal<PdfAnnotationListItem[]>([]);

  readonly isInitialScrollDone = signal(false);

  /** To open the page there once the number of pages is known; null when the page is known. */
  private readonly openAtPercentage = signal<number | null>(null);
  protected readonly knownPage = computed(() => this.openAtPercentage() === null ? this.page() : null);
  /** Null before the book is open. */
  protected readonly currentPlace = computed(() =>
    this.isInitialScrollDone() ? {cfi: null, page: this.page(), percentage: percentageOf(this.page(), this.totalPages())} : null);

  readonly pageColor = computed(() => this.isDarkTheme() ? PDF_PAGE_COLOR.dark : PDF_PAGE_COLOR.light);
  readonly headerShown = computed(() => this.headerVisible() || this.isSearchOpen() || this.isToolbarOverflowOpen());
  readonly footerShown = computed(() => this.footerVisible() || (isTouchScreen() && this.viewerMode() === 'document'));
  readonly rightBarColor = computed(() => {
    if (this.viewerMode() === 'document') return this.isDarkTheme() ? '#2d2d2d' : '#f0f0f0';
    return this.pageColor();
  });
  readonly topBarColor = computed(() =>
    this.viewerMode() !== 'document' && this.headerShown() ? 'var(--reader-chrome-bg)' : this.rightBarColor());
  readonly bottomBarColor = computed(() => this.footerShown() ? 'var(--reader-chrome-bg)' : this.pageColor());
  protected readonly visibilityManager = new ReaderHeaderFooterVisibilityManager(window.innerHeight, !isTouchScreen());

  readonly sliderTicks = computed(() => {
    const total = this.totalPages();
    if (total <= 1) return [];
    const step = Math.max(1, Math.floor(total / 10));
    const ticks: number[] = [];
    for (let i = 1; i <= total; i += step) ticks.push(i);
    if (ticks[ticks.length - 1] !== total) ticks.push(total);
    return ticks;
  });

  readonly isCurrentPageBookmarked = computed(() => {
    this.pdfBookmarks(); // re-evaluate when bookmark list changes
    return this.pdfBookmarkService.isPageBookmarked(this.page());
  });

  // Zoom presets
  readonly zoomPresets: { label: string; value: string }[] = [
    { label: 'Fit Page', value: 'fit-page' },
    { label: 'Fit Width', value: 'fit-width' },
    { label: '50%', value: '50%' },
    { label: '75%', value: '75%' },
    { label: '100%', value: '100%' },
    { label: '125%', value: '125%' },
    { label: '150%', value: '150%' },
    { label: '200%', value: '200%' },
  ];

  // --- Internal state (not template-bound) ---
  canPrint = false;
  bookData!: string;
  bookId!: number;
  bookFileId?: number;
  private spread!: 'none' | 'even' | 'odd';
  private readonly DOC_VIEWER_DISMISSED_KEY = 'grimmory_doc_viewer_info_dismissed';

  // Doc mode (iframe) state
  private embedPdfIframe: HTMLIFrameElement | null = null;
  private embedPdfMessageHandler?: (e: MessageEvent) => void;
  private embedPdfSaveResolve?: (buffer: ArrayBuffer | null) => void;
  private embedPdfSaveTimer?: ReturnType<typeof setTimeout>;
  private embedPdfSavePromise?: Promise<boolean>;
  private pendingPdfBuffer?: ArrayBuffer;
  private initTimeout?: ReturnType<typeof setTimeout>;
  private isInitializingBookViewer = false;
  private pdfFetchAbortController?: AbortController;
  private suppressProgressSave = false;
  /** Where a viewer that is loading opens. */
  private initialPage = 1;
  /** Where Moon+ is, if the book is to be opened there. It is only asked for once for a book. */
  private placeToOpen: Promise<ReaderPlace | null> = Promise.resolve(null);
  private readonly viewerMoves = new ViewerMoves();
  private windowWidth = window.innerWidth;
  /** How often the viewer was sent to a page: what it named before that doesn't count any more. */
  private timesSent = 0;
  /** Set in the document viewer's own menu. */
  private docSpread: PageSpread = 'none';
  private pendingDocTargetPage: number | null = null;
  private docProgressReleaseTimer?: ReturnType<typeof setTimeout>;
  private closeReaderPromise: Promise<void> | null = null;
  readonly isClosingReader = signal(false);
  readonly isSavingDocument = signal(false);

  // Book mode state
  private bookViewerInitialized = false;

  private movesCleanup?: () => void;
  private mouseCleanup?: () => void;
  private documentClickCleanup?: () => void;
  private keydownCleanup?: () => void;
  private touchCleanup?: () => void;

  readonly overflowMenuRef = viewChild<ElementRef<HTMLDivElement>>('overflowMenu');
  readonly bookViewerContainerRef = viewChild<ElementRef<HTMLDivElement>>('bookViewerContainer');
  private touchStartX = 0;
  private touchStartY = 0;
  private touchStartTime = 0;
  private touchMoveCount = 0;
  private readonly SWIPE_THRESHOLD = 50;
  private readonly TAP_ZONE_RATIO = 0.25;
  private readonly TAP_MAX_DURATION = 300;

  // Annotation tools
  readonly annotationColors = ['#FFEB3B', '#4CAF50', '#2196F3', '#E91E63', '#9C27B0', '#FF5722'];
  activeAnnotationColor = '#FFEB3B';

  // Search
  readonly searchInputRef = viewChild<ElementRef<HTMLInputElement>>('searchInput');
  private readonly searchQuery$ = new Subject<string>();
  private dbAnnotationIds = new Set<string>();

  private altBookType?: string;
  private readonly annotationSaveSubject = new Subject<void>();
  private readonly annotationCacheSubject = new Subject<void>();
  private annotationsLoaded = false;
  private hasFailedToLoad = false;
  private hasNewsFromMoon = false;
  private isImportingAnnotations = false;
  /** The annotations as they were exported last, for when the reader goes away and can't wait for an export. */
  private lastAnnotations: AnnotationTransferItem[] = [];
  private readonly annotationChanges = new AnnotationChanges();
  /** What is stored is in the old format of pdf.js, and has to be replaced as a whole once. */
  private savesAllAnnotations = false;
  /** One request after the other, as a later one can be about the same annotation. */
  private annotationSaving: Promise<void> = Promise.resolve();
  private pdfBlobUrl: string | null = null;
  private userPanPreferred = false;

  constructor() {
    this.visibilityManager.onStateChange(state => {
      this.headerVisible.set(state.headerVisible);
      this.footerVisible.set(state.footerVisible);
    });

    setupReaderEdges(this.pageColor);
  }

  ngOnInit(): void {
    const dismissed = localStorage.getItem(this.DOC_VIEWER_DISMISSED_KEY);
    this.isDocViewerInfoVisible.set(dismissed !== 'true');

    let lastIsPhone: boolean | null = null;
    const syncPhoneMode = () => {
      const nextIsPhone = window.innerWidth < 768;
      if (nextIsPhone === lastIsPhone) return;

      lastIsPhone = nextIsPhone;
      this.isPhone.set(nextIsPhone);

      if (nextIsPhone) {
        this.applyPanMode(true);
      } else {
        this.applyPanMode(this.userPanPreferred);
      }
    };

    syncPhoneMode();
    window.addEventListener('resize', syncPhoneMode);
    this.destroyRef.onDestroy(() => window.removeEventListener('resize', syncPhoneMode));

    setTimeout(() => this.wakeLockService.enable(), 1000);
    document.addEventListener('fullscreenchange', this.onFullscreenChange);

    this.t.langChanges$
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe(lang => {
        if (this.viewerMode() === 'book') {
          this.embedPdfBook.setLocale(lang);
        } else if (this.embedPdfIframe?.contentWindow) {
          this.embedPdfIframe.contentWindow.postMessage({ type: 'setLocale', locale: lang }, location.origin);
        }
      });

    // Listen for mousemove outside Angular zone to avoid constant change detection
    this.ngZone.runOutsideAngular(() => {
      this.movesCleanup = this.noticeMoves(window);
      const mouseMoveHandler = (e: MouseEvent) => this.visibilityManager.handleMouseMove(e.clientY);
      const mouseLeaveHandler = () => this.visibilityManager.handleMouseLeave();
      document.addEventListener('mousemove', mouseMoveHandler);
      document.addEventListener('mouseover', mouseMoveHandler);
      document.addEventListener('mouseleave', mouseLeaveHandler);
      this.mouseCleanup = () => {
        document.removeEventListener('mousemove', mouseMoveHandler);
        document.removeEventListener('mouseover', mouseMoveHandler);
        document.removeEventListener('mouseleave', mouseLeaveHandler);
      };

      const clickHandler = (e: MouseEvent) => {
        if (!this.isZoomMenuOpen()) return;
        const wrapper = document.querySelector('.zoom-menu-wrapper');
        if (wrapper && !wrapper.contains(e.target as Node)) {
          this.ngZone.run(() => {
            this.isZoomMenuOpen.set(false);
          });
        }
      };
      document.addEventListener('click', clickHandler, true);
      this.documentClickCleanup = () => document.removeEventListener('click', clickHandler, true);

      // Intercept 'x' key to prevent EmbedPDF from reloading the page;
      // instead close the reader via SPA navigation.
      const keydownHandler = (e: KeyboardEvent) => {
        if (this.moonReader.offer()) return;
        const isEditing = e.composedPath().some((target) => {
          const el = target as HTMLElement;
          return el.tagName === 'INPUT' || el.tagName === 'TEXTAREA' || el.isContentEditable;
        });

        if (e.key === 'x' || e.key === 'X') {
          if (isEditing) return;
          e.preventDefault();
          e.stopPropagation();
          this.ngZone.run(() => this.closeReader());
        }

        // Search: Ctrl+F, Cmd+F, or "/"
        if (((e.ctrlKey || e.metaKey) && (e.key === 'f' || e.key === 'F')) || (e.key === '/' && !isEditing)) {
          if (isEditing) return;
          e.preventDefault();
          e.stopPropagation();
          this.ngZone.run(() => {
            if (!this.isSearchOpen()) {
              this.toggleSearch();
            } else {
              this.searchInputRef()?.nativeElement.focus();
            }
          });
        }

        if (e.key === 'Escape') {
          if (this.isSearchOpen()) {
            e.preventDefault();
            e.stopPropagation();
            this.ngZone.run(() => this.closeSearch());
          } else if (this.sidebarOpen()) {
            e.preventDefault();
            e.stopPropagation();
            this.ngZone.run(() => this.sidebarOpen.set(false));
          }
        }
      };
      document.addEventListener('keydown', keydownHandler, true);
      this.keydownCleanup = () => document.removeEventListener('keydown', keydownHandler, true);

      // Touch gestures for mobile navigation
      const touchStartHandler = (e: TouchEvent) => {
        this.touchStartX = e.changedTouches[0].clientX;
        this.touchStartY = e.changedTouches[0].clientY;
        this.touchStartTime = Date.now();
        this.touchMoveCount = 0;
      };
      const touchMoveHandler = () => { this.touchMoveCount++; };
      const touchEndHandler = (e: TouchEvent) => {
        this.handleTouchEnd(e);
      };
      document.addEventListener('touchstart', touchStartHandler, { passive: true });
      document.addEventListener('touchmove', touchMoveHandler, { passive: true });
      document.addEventListener('touchend', touchEndHandler, { passive: true });
      this.touchCleanup = () => {
        document.removeEventListener('touchstart', touchStartHandler);
        document.removeEventListener('touchmove', touchMoveHandler);
        document.removeEventListener('touchend', touchEndHandler);
      };
    });

    this.annotationSaveSubject
      .pipe(
        debounceTime(1500),
        takeUntilDestroyed(this.destroyRef)
      )
      .subscribe(() => this.persistAnnotations());

    this.moonReader.lateJumps$
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe(({page, percent}) => this.goToPage(page ?? pageAt(percent, this.totalPages()), 'instant', {isTurned: false}));

    this.moonReader.highlightsChanged$
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe(() => {
        this.hasNewsFromMoon = true;
        this.showNewsFromMoon();
      });

    // Debounced search
    this.searchQuery$.pipe(
      takeUntilDestroyed(this.destroyRef),
      debounceTime(400),
      filter(() => this.isSearchOpen())
    ).subscribe(query => {
      if (query.length > 1) {
        this.embedPdfBook.searchAllPages(query);
      }
    });

    // Keep lastAnnotations warm so persistAnnotationsSync() always has fresh data

    this.annotationCacheSubject
      .pipe(
        debounceTime(500),
        takeUntilDestroyed(this.destroyRef)
      )
      .subscribe(() => this.cacheAnnotationData());

    this.route.paramMap.pipe(
      takeUntilDestroyed(this.destroyRef),
      switchMap((params) => {
        this.isLoading.set(true);
        this.bookId = +params.get('bookId')!;
        this.altBookType = this.route.snapshot.queryParamMap.get('bookType') ?? undefined;

        return from(this.bookService.fetchFreshBookDetail(this.bookId, false)).pipe(
          switchMap((book) => {
            if (this.altBookType) {
              const altFile = book.alternativeFormats?.find(f => f.bookType === this.altBookType);
              this.bookFileId = altFile?.id;
            } else {
              this.bookFileId = book.primaryFile?.id;
            }
            this.progress.initialize(this.bookId, this.bookFileId);
            if (this.bookFileId) {
              const {page = null, percentage = null, percentageInFile = null} = book.pdfProgress ?? {};
              this.moonReader.look({bookId: this.bookId, bookFileId: this.bookFileId}, {cfi: null, page, percentage: page ? percentage : percentageInFile}, this.progress);
            }

            return forkJoin([
              this.bookService.getBookSetting(this.bookId, this.bookFileId!),
              this.userService.getMyself()
            ]).pipe(map(([bookSetting, myself]) => ({ book, bookSetting, myself })));
          })
        );
      }),
      switchMap(({book, bookSetting, myself}) => {
        return this.getBookData(this.bookId.toString(), this.altBookType).pipe(
          map(bookData => ({book, bookSetting, myself, bookData}))
        );
      })
    ).subscribe({
      next: ({ book, bookSetting, myself, bookData }) => {
        const pdfMeta = book;
        const pdfPrefs = bookSetting;

        this.pageTitle.setBookPageTitle(pdfMeta);
        this.bookTitle.set(pdfMeta.metadata?.title || '');

        const globalOrIndividual = myself.userSettings.perBookSetting.pdf;
        let zoomVal: string;
        let spreadVal: 'none' | 'even' | 'odd';
        let scrollLayoutVal: PdfScrollLayout;
        if (globalOrIndividual === 'Global') {
          zoomVal = myself.userSettings.pdfReaderSetting.pageZoom || 'page-fit';
          spreadVal = (myself.userSettings.pdfReaderSetting.pageSpread || 'none') === 'off' ? 'none' : (myself.userSettings.pdfReaderSetting.pageSpread as 'none' | 'even' | 'odd') || 'none';
          scrollLayoutVal = myself.userSettings.pdfReaderSetting.scrollLayout || 'vertical';
        } else {
          zoomVal = pdfPrefs.pdfSettings?.zoom || myself.userSettings.pdfReaderSetting.pageZoom || 'page-fit';
          const rawSpread = pdfPrefs.pdfSettings?.spread || myself.userSettings.pdfReaderSetting.pageSpread || 'none';
          spreadVal = rawSpread === 'off' ? 'none' : rawSpread;
          scrollLayoutVal = pdfPrefs.pdfSettings?.scrollLayout
            || myself.userSettings.pdfReaderSetting.scrollLayout
            || 'vertical';
          this.isDarkTheme.set(pdfPrefs.pdfSettings?.isDarkTheme ?? true);
        }
        this.spread = spreadVal;
        this.spreadMode.set(spreadVal);
        this.scrollLayout.set(scrollLayoutVal);
        this.canPrint = myself.permissions.canDownload || myself.permissions.admin;
        this.openAt(pdfMeta.pdfProgress?.page, pdfMeta.pdfProgress?.percentageInFile);
        this.zoom.set(this.normalizeZoom(zoomVal));
        this.bookData = bookData;
        this.isInitialScrollDone.set(false);
        this.isLoading.set(false);
        this.placeToOpen = this.moonReader.placeToOpen();

        // Schedule viewer initialization after the template renders the container
        afterNextRender(() => {
          this.ngZone.runOutsideAngular(() => this.initBookViewer());
        }, { injector: this.injector });
      },
      error: () => {
        this.messageService.add({ severity: 'error', summary: this.t.translate('common.error'), detail: this.t.translate('readerPdf.toast.failedToLoadBook') });
        this.isLoading.set(false);
      }
    });
  }

  dismissDocViewerInfo(): void {
    this.isDocViewerInfoVisible.set(false);
    localStorage.setItem(this.DOC_VIEWER_DISMISSED_KEY, 'true');
  }

  // --- Book viewer (EmbedPDF direct) ---

  private async initBookViewer(): Promise<void> {
    if (this.viewerMode() !== 'book' || this.bookViewerInitialized || this.isInitializingBookViewer) return;

    const targetEl = this.bookViewerContainerRef()?.nativeElement;
    if (!targetEl) return;

    this.isInitializingBookViewer = true;

    // Capture current book state to ensure consistency across async calls
    const currentBookId = this.bookId;
    const currentBookData = this.bookData;

    try {
      // Abort any pending fetch from a previous (stale) initialization attempt
      if (this.pdfFetchAbortController) {
        this.pdfFetchAbortController.abort();
      }
      this.pdfFetchAbortController = new AbortController();

      let pdfUrl: string;
      if (this.pdfBlobUrl) {
        pdfUrl = this.pdfBlobUrl;
      } else if (currentBookData.startsWith('blob:')) {
        pdfUrl = currentBookData;
      } else {
        pdfUrl = await this.fetchAsObjectUrl(currentBookData, this.pdfFetchAbortController.signal);
        this.revokePdfBlobUrl();
        this.pdfBlobUrl = pdfUrl;
      }

      const moonPlace = await this.placeToOpen;

      // Check if we were aborted or navigated away meanwhile
      if (this.pdfFetchAbortController.signal.aborted || currentBookId !== this.bookId || this.viewerMode() !== 'book') {
        return;
      }

      this.suppressProgressSave = true;
      this.placeToOpen = Promise.resolve(null);
      if (moonPlace) {
        this.openAt(moonPlace.page, moonPlace.percent);
      }

      await this.embedPdfBook.init(
        targetEl,
        pdfUrl,
        this.isDarkTheme() ? 'dark' : 'light',
        this.t.getActiveLang()
      );
      this.bookViewerInitialized = true;
      this.embedPdfBook.setScrollLayout(this.scrollLayout());

      if (this.isPanActive()) {
        this.embedPdfBook.setPanMode(true);
      }

      // Initialize bookmark service early so toggleBookmark works before documentOpened$
      this.pdfBookmarkService.initialize(this.bookId);

      // Subscribe to page changes (outside zone, debounced). It is told at each scroll, too, which mustn't put off the page.
      this.embedPdfBook.pageChange$.pipe(
        takeUntilDestroyed(this.destroyRef),
        filter(({pageNumber}) => this.isGoneTo(pageNumber)),
        map(({pageNumber}) => ({pageNumber, timesSent: this.timesSent})),
        distinctUntilChanged((a, b) => a.pageNumber === b.pageNumber && a.timesSent === b.timesSent),
        debounceTime(100),
        filter(({timesSent}) => timesSent === this.timesSent)
      ).subscribe(({pageNumber}) => this.ngZone.run(() => this.onPageChange(pageNumber)));

      // Subscribe to annotation events for debounced save
      this.embedPdfBook.annotationEvent$.pipe(
        takeUntilDestroyed(this.destroyRef)
      ).subscribe((ev) => {
        this.ngZone.run(() => {
          // EmbedPDF says that one was committed after anyone did something, which it told before, and also for each that was only loaded.
          const isOnlyCommitted = 'committed' in ev && ev.committed;
          if (this.annotationsLoaded && !this.isImportingAnnotations && !isOnlyCommitted) {
            // Update the set of tracked IDs for synchronization
            if (ev.type === 'create' || ev.type === 'update') {
              const id = ev.annotation?.id;
              // Only track specifically allowed user annotation types (exclude links, etc.)
              const type = ev.annotation?.type as number;
              const isAllowed = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 15].includes(type);

              if (id && isAllowed) {
                if (ev.type === 'create') {
                  this.annotationChanges.created(id);
                } else {
                  this.annotationChanges.changed(id, this.dbAnnotationIds.has(id));
                }
                this.dbAnnotationIds.add(id);
              }
            } else if (ev.type === 'delete') {
              const id = ev.annotation?.id;
              if (id) {
                this.annotationChanges.deleted(id);
                this.dbAnnotationIds.delete(id);
              }
            }

            this.annotationSaveSubject.next();
            this.annotationCacheSubject.next();
            this.refreshAnnotationList();
          }
        });
      });

      // Subscribe to document opened
      this.embedPdfBook.documentOpened$.pipe(
        takeUntilDestroyed(this.destroyRef)
      ).subscribe(ev => {
        this.totalPages.set(ev.pageCount);
        this.findPageToOpen(ev.pageCount);
        const currentPage = this.page();
        const percentage = percentageOf(currentPage, ev.pageCount);
        this.readingSessionService.startSession(this.bookId, "PDF", currentPage.toString(), percentage);
        this.readingSessionService.updateProgress(currentPage.toString(), percentage);

        // Apply saved zoom level
        const currentZoom = this.zoom();
        if (currentZoom && currentZoom !== 'fit-page') {
          this.embedPdfBook.setZoomLevel(currentZoom);
        }

        // Apply saved spread mode
        if (this.spread && this.spread !== 'none') {
          this.embedPdfBook.setSpreadMode(this.spread);
          this.spreadMode.set(this.spread);
        }
        this.embedPdfBook.setScrollLayout(this.scrollLayout());
      });

      // Use onLayoutReady for initial page scroll (fires when document layout is calculated)
      this.embedPdfBook.layoutReady$.pipe(
        takeUntilDestroyed(this.destroyRef),
        take(1)
      ).subscribe(() => {
        this.totalPages.set(this.embedPdfBook.totalPages);
        this.findPageToOpen(this.totalPages());
        const currentPage = this.initialPage;
        const opened = () => {
          if (this.initialPage !== currentPage) {
            this.embedPdfBook.scrollToPage(this.initialPage, 'instant');
          }
          this.bookOpened();
        };
        if (currentPage > 1) {
          this.embedPdfBook.scrollToPage(currentPage, 'instant');

          // Wait for the scroll to be processed before revealing the viewer.
          // EmbedPDF processes scrollToPage asynchronously, so revealing
          // immediately would flash page 1 before jumping to the target.
          const scrollSub = this.embedPdfBook.pageChange$.pipe(
            filter(ev => ev.pageNumber >= currentPage - 1),
            take(1)
          ).subscribe(() => {
            this.ngZone.run(opened);
          });
          // Fallback in case pageChange$ doesn't fire (e.g. single-page PDF)
          setTimeout(() => {
            if (!this.isInitialScrollDone()) {
              scrollSub.unsubscribe();
              this.ngZone.run(opened);
            }
          }, 800);
        } else {
          opened();
        }

        // Load outline, bookmarks, and annotations after layout is ready and settled
        this.loadOutline();
        this.loadBookmarks();
        this.loadAnnotations();
      });

    } catch (err) {
      console.error('[BookViewer] Init failed:', err);
      this.suppressProgressSave = false;
      this.messageService.add({
        severity: 'error',
        summary: this.t.translate('common.error'),
        detail: this.t.translate('readerPdf.toast.failedToLoadBook')
      });
    } finally {
      this.isInitializingBookViewer = false;
    }
  }

  /** Decides on which page the book opens: with only a percentage, once {@link findPageToOpen} knows how many there are. */
  private openAt(page: number | null | undefined, percentage: number | null | undefined): void {
    this.openAtPercentage.set(page ? null : percentage ?? null);
    this.initialPage = page || 1;
    this.page.set(this.initialPage);
  }

  private findPageToOpen(pageCount: number): void {
    const percentage = this.openAtPercentage();
    if (percentage !== null && pageCount > 0) {
      this.openAt(pageAt(percentage, pageCount), percentage);
    }
  }

  private bookOpened(): void {
    this.isInitialScrollDone.set(true);
    this.releaseProgressPersistence();
    void this.moonReader.opened(this.currentPlace);
  }

  private async fetchAsObjectUrl(url: string, signal?: AbortSignal): Promise<string> {
    const headers: Record<string, string> = {};
    const token = this.authService.getInternalAccessToken();
    if (token) {
      headers['Authorization'] = `Bearer ${token}`;
    }
    try {
      const response = await fetch(url, { headers, credentials: 'include', signal });
      if (!response.ok) throw new Error(`PDF fetch failed: ${response.status}`);
      const blob = await response.blob();
      return URL.createObjectURL(blob);
    } catch (err: unknown) {
      if (err instanceof Error && err.name === 'AbortError') {
        console.info('[PDF Reader] Fetch aborted for:', url);
        return '';
      }
      throw err;
    }
  }

  private destroyBookViewer(revoke = true): void {
    this.embedPdfBook.destroy();
    this.bookViewerInitialized = false;
    if (revoke) {
      this.revokePdfBlobUrl();
    }
  }

  private async loadOutline(): Promise<void> {
    this.outline.set(await this.embedPdfBook.getOutline());
  }

  private loadBookmarks(): void {
    this.pdfBookmarkService.loadBookmarks().subscribe(bookmarks => {
      this.pdfBookmarks.set(bookmarks);
    });
  }

  private loadAnnotations(): void {
    this.pdfAnnotationService.getAnnotations(this.bookId).subscribe({
      next: async (response) => {
        console.info('[PDF Annotations] GET response:', response);
        if (response?.data) {
          const allItems = parseStoredAnnotations(response.data);
          this.savesAllAnnotations = !isChangeable(response.data);
          this.lastAnnotations = allItems;
          this.dbAnnotationIds = new Set(allItems.map(i => i.annotation.id));

          // Deduplicate items based on annotation ID to heal previous corruption
          const seenIds = new Set<string>();
          const items = allItems.filter(item => {
            if (seenIds.has(item.annotation.id)) return false;
            seenIds.add(item.annotation.id);
            return true;
          });

          if (allItems.length !== items.length) {
            console.warn('[PDF Annotations] Deduplicated from', allItems.length, 'to', items.length);
          }

          if (items.length > 0) {
            this.isImportingAnnotations = true;
            try {
              // Chunk the import to prevent script timeout and keep UI responsive
              const CHUNK_SIZE = 500;
              for (let i = 0; i < items.length; i += CHUNK_SIZE) {
                const chunk = items.slice(i, i + CHUNK_SIZE);
                await this.embedPdfBook.importAnnotations(chunk);
                // Breathe to prevent long-task timeouts
                if (items.length > CHUNK_SIZE) {
                  await new Promise(r => setTimeout(r, 0));
                }
              }
              console.info('[PDF Annotations] Import complete');
            } catch (err) {
              console.error('[PDF Annotations] Import failed:', err);
            } finally {
              this.isImportingAnnotations = false;
              this.annotationsLoaded = true;
              this.cacheAnnotationData();
              this.refreshAnnotationList();
              this.showNewsFromMoon();
            }
            return;
          }
        }
        console.info('[PDF Annotations] No stored annotations, annotationsLoaded=true');
        this.annotationsLoaded = true;
        this.refreshAnnotationList();
        this.showNewsFromMoon();
      },
      error: (err) => {
        console.warn('[PDF Annotations] GET error:', err);
        this.hasFailedToLoad = true;
        this.annotationsLoaded = true;
      }
    });
  }

  /** What a sync did to the annotations after they were loaded. What someone does here meanwhile stays. */
  private showNewsFromMoon(): void {
    if (!this.hasNewsFromMoon || !this.annotationsLoaded || !this.bookId || this.viewerMode() === 'document') return;
    this.hasNewsFromMoon = false;
    // Not while something is being saved: the server wouldn't have that yet.
    this.annotationSaving = this.annotationSaving.then(() => this.loadNewsFromMoon(this.bookId));
  }

  private async loadNewsFromMoon(bookId: number): Promise<void> {
    const before = new Set(this.dbAnnotationIds);
    try {
      const response = await firstValueFrom(this.pdfAnnotationService.getAnnotations(bookId));
      await this.showAsStored(before, parseStoredAnnotations(response?.data));
    } catch (err) {
      console.warn('[PDF Annotations] Failed to show those from Moon+:', err);
    }
  }

  /** @param before the ids of those that the server had when it was asked */
  private async showAsStored(before: ReadonlySet<string>, stored: AnnotationTransferItem[]): Promise<void> {
    const shown = new Map((await this.embedPdfBook.exportAnnotations()).map(item => [item.annotation.id, item.annotation]));
    const storedIds = new Set(stored.map(({annotation}) => annotation.id));
    const isUntouched = (id: string) => this.dbAnnotationIds.has(id) && !this.annotationChanges.has(id);
    // The viewer tells of these at once, as if someone had done them here.
    this.isImportingAnnotations = true;
    try {
      for (const {annotation} of stored) {
        const ours = shown.get(annotation.id);
        if (ours && isUntouched(annotation.id) && looksDifferent(ours, annotation)) {
          this.embedPdfBook.updateAnnotation(annotation.pageIndex, annotation.id, annotation);
        }
      }
      for (const id of before) {
        const ours = shown.get(id);
        if (ours && !storedIds.has(id) && isUntouched(id)) {
          this.embedPdfBook.deleteAnnotation(ours.pageIndex, id);
          this.dbAnnotationIds.delete(id);
        }
      }
    } finally {
      this.isImportingAnnotations = false;
    }
    const added = stored.filter(({annotation}) => !before.has(annotation.id) && !this.dbAnnotationIds.has(annotation.id) && !this.annotationChanges.has(annotation.id));
    added.forEach(({annotation}) => this.dbAnnotationIds.add(annotation.id));
    await this.embedPdfBook.importAnnotations(added);
    this.cacheAnnotationData();
    await this.refreshAnnotationList();
  }

  private async refreshAnnotationList(): Promise<void> {
    if (!this.annotationsLoaded || this.viewerMode() === 'document') return;
    try {
      const allItems = await this.embedPdfBook.exportAnnotations();
      const items = this.filterAndDeduplicateAnnotations(allItems);
      console.info(`[PDF Annotations] refresh list: exported ${allItems.length}, kept ${items.length}`);
      this.annotationListItems.set(items.map(item => {
        const ann = item.annotation as unknown as Record<string, unknown>;
        return {
          id: String(ann['id'] || ''),
          pageIndex: (ann['pageIndex'] as number) ?? 0,
          type: this.getAnnotationTypeName(ann['type'] as number),
          color: (ann['strokeColor'] ?? ann['color']) as string | undefined,
          text: ann['contents'] as string | undefined,
        };
      }));
    } catch {
      this.annotationListItems.set([]);
    }
  }

  private getAnnotationTypeName(type: number): string {
    switch (type) {
      case 9: return 'Highlight';
      case 15: return 'Ink';
      case 3: return 'Text';
      default: return 'Annotation';
    }
  }

  // --- Annotation tools ---

  private applyPanMode(active: boolean): void {
    this.isPanActive.set(active);
    if (active) {
      this.activeAnnotationTool.set(null);
      this.embedPdfBook.setActiveTool(null);
    }
    if (this.bookViewerInitialized) {
      this.embedPdfBook.setPanMode(active);
    }
    if (this.viewerMode() === 'document' && this.embedPdfIframe?.contentWindow) {
      this.embedPdfIframe.contentWindow.postMessage({ type: 'setPanMode', enable: active }, location.origin);
    }
  }


  toggleAnnotationTool(toolId: string | null): void {
    if (this.activeAnnotationTool() === toolId) {
      this.activeAnnotationTool.set(null);
    } else {
      this.userPanPreferred = false;
      this.applyPanMode(false);
      this.activeAnnotationTool.set(toolId);
    }
    this.embedPdfBook.setActiveTool(this.activeAnnotationTool());
  }


  togglePanMode(): void {
    const nextValue = !this.isPanActive();
    this.userPanPreferred = nextValue;
    this.applyPanMode(nextValue);
  }


  setAnnotationColor(color: string): void {
    this.activeAnnotationColor = color;
  }

  // --- Search ---

  toggleSearch(): void {
    this.isSearchOpen.update(v => !v);
    if (this.isSearchOpen()) {
      afterNextRender(() => this.searchInputRef()?.nativeElement.focus(), { injector: this.injector });
      this.embedPdfBook.startSearch();
    } else {
      this.searchQuery.set('');
      this.embedPdfBook.stopSearch();
    }
  }

  closeSearch(): void {
    this.isSearchOpen.set(false);
    this.searchQuery.set('');
    this.embedPdfBook.stopSearch();
  }

  performAction(id: string): void {
    switch (id) {
      case 'sidebar': this.toggleSidebar(); break;
      case 'search': this.toggleSearch(); break;
      case 'highlight': this.toggleAnnotationTool('highlight'); break;
      case 'freeText': this.toggleAnnotationTool('freeText'); break;
      case 'ink': this.toggleAnnotationTool('ink'); break;
      case 'pan': this.togglePanMode(); break;
      case 'bookmark': this.toggleBookmark(); break;
      case 'zoomOut': this.embedPdfBook.zoomOut(); break;
      case 'zoomIn': this.embedPdfBook.zoomIn(); break;
      case 'spreadMode': this.cycleSpreadMode(); break;
      case 'scrollLayout': this.cycleScrollLayout(); break;
      case 'rotate': this.rotateClockwise(); break;
      case 'theme': this.toggleDarkTheme(); break;
      case 'fullscreen': this.toggleFullscreen(); break;
      case 'overflow': this.toggleToolbarOverflow(); break;
    }
  }

  onSearchQueryChange(value: string): void {
    this.searchQuery.set(value);
    this.searchQuery$.next(value);
  }

  onSearchNext(): void {
    this.embedPdfBook.nextSearchResult();
  }

  onSearchPrevious(): void {
    this.embedPdfBook.previousSearchResult();
  }

  // --- Zoom ---

  toggleZoomMenu(): void {
    this.isZoomMenuOpen.update(v => !v);
  }

  setZoomPreset(value: string): void {
    this.zoom.set(value);
    this.embedPdfBook.setZoomLevel(value);
    this.isZoomMenuOpen.set(false);
    this.updateViewerSetting();
  }

  // --- Spread ---

  cycleSpreadMode(): void {
    const modes: ('none' | 'odd' | 'even')[] = ['none', 'odd', 'even'];
    const idx = modes.indexOf(this.spreadMode());
    const next = modes[(idx + 1) % modes.length];
    this.spreadMode.set(next);
    this.spread = next;
    this.embedPdfBook.setSpreadMode(next, this.page());
    this.updateViewerSetting();
  }

  cycleScrollLayout(): void {
    const nextLayout: PdfScrollLayout = this.scrollLayout() === 'vertical' ? 'horizontal' : 'vertical';
    this.scrollLayout.set(nextLayout);
    if (this.viewerMode() === 'book') {
      this.embedPdfBook.setScrollLayout(nextLayout, this.page());
    } else if (this.embedPdfIframe?.contentWindow) {
      this.embedPdfIframe.contentWindow.postMessage({ type: 'setScrollLayout', layout: nextLayout, page: this.page() }, location.origin);
    }
    this.updateViewerSetting();
  }

  // --- Rotate ---

  rotateClockwise(): void {
    this.embedPdfBook.rotateClockwise();
    this.embedPdfBook.scrollToPage(this.page(), 'instant');
  }

  // --- Bookmarks ---

  toggleBookmark(): void {
    this.pdfBookmarkService.toggleBookmark(this.page()).subscribe(success => {
      if (success) {
        this.pdfBookmarks.set(this.pdfBookmarkService.getAllBookmarks());
      }
    });
  }

  onDeleteBookmark(bookmarkId: number): void {
    this.pdfBookmarkService.deleteBookmark(bookmarkId).subscribe(success => {
      if (success) {
        this.pdfBookmarks.set(this.pdfBookmarkService.getAllBookmarks());
      }
    });
  }

  onDeleteAnnotation(annotationId: string): void {
    const items = this.annotationListItems();
    const item = items.find(a => a.id === annotationId);
    if (item) {
      this.embedPdfBook.deleteAnnotation(item.pageIndex, annotationId);
      this.annotationListItems.set(items.filter(a => a.id !== annotationId));
      this.annotationSaveSubject.next();
    }
  }

  // --- Sidebar ---

  toggleSidebar(): void {
    this.sidebarOpen.update(v => !v);
  }

  onSidebarClosed(): void {
    this.sidebarOpen.set(false);
  }

  onSidebarNavigateToPage(pageNumber: number): void {
    this.sidebarOpen.set(false);
    this.goToPage(pageNumber, 'smooth');
  }

  // --- Viewer mode switching ---

  async setViewerMode(mode: 'book' | 'document') {
    if (mode === this.viewerMode()) return;

    this.persistProgress(true);

    this.docViewerReady.set(false);
    if (this.initTimeout) {
      clearTimeout(this.initTimeout);
      this.initTimeout = undefined;
    }
    this.clearDocProgressReleaseTimer();

    if (mode === 'document') {
      this.initialPage = this.page();
      this.pendingDocTargetPage = this.initialPage > 1 ? this.initialPage : null;
      this.suppressProgressSave = true;
      // Ensure annotations are captured before destroying the book viewer
      await this.persistAnnotations();
      this.destroyBookViewer(false); // Do not revoke blob URL
      this.viewerMode.set(mode);
      this.initTimeout = setTimeout(() => {
        this.initTimeout = undefined;
        this.initDocViewerIframe();
      }, 100);
    } else {
      this.initialPage = this.page();
      this.pendingDocTargetPage = null;
      // Switching from doc to book — save in background, don't block the switch
      if (this.embedPdfIframe) {
        this.saveEmbedPdfDocument().finally(() => this.destroyDocViewerIframe());
      }
      this.viewerMode.set(mode);
      this.isInitialScrollDone.set(false);
      this.initTimeout = setTimeout(() => {
        this.initTimeout = undefined;
        this.initBookViewer();
      }, 150);
    }
  }

  // --- Doc viewer (iframe) ---

  private async initDocViewerIframe() {
    if (this.embedPdfIframe) return;

    try {
      let pdfBuffer: ArrayBuffer;

      const source = this.pdfBlobUrl || this.bookData;
      if (source.startsWith('blob:')) {
        const res = await fetch(source);
        pdfBuffer = await res.arrayBuffer();
      } else {
        const headers: Record<string, string> = {};
        const token = this.authService.getInternalAccessToken();
        if (token) {
          headers['Authorization'] = `Bearer ${token}`;
        }
        const response = await fetch(source, {headers, credentials: 'include'});
        if (!response.ok) {
          throw new Error(`PDF fetch failed: ${response.status}`);
        }
        pdfBuffer = await response.arrayBuffer();
      }

      if (this.viewerMode() !== 'document') return;

      const targetEl = document.getElementById('embedpdf-viewer');
      if (!targetEl) throw new Error('#embedpdf-viewer not found');

      const iframe = document.createElement('iframe');
      iframe.src = '/assets/embedpdf-frame.html';
      iframe.style.cssText = 'width:100%;height:100%;border:none;';
      iframe.setAttribute('allow', 'fullscreen');

      this.embedPdfMessageHandler = (e: MessageEvent) => {
        if (e.origin !== location.origin) return;
        if (e.source !== iframe.contentWindow) return;
        this.handleEmbedPdfMessage(e.data);
      };
      window.addEventListener('message', this.embedPdfMessageHandler);

      await new Promise<void>((resolve) => {
        iframe.onload = () => resolve();
        targetEl.appendChild(iframe);
      });

      this.embedPdfIframe = iframe;
      this.pendingPdfBuffer = pdfBuffer;
      this.docSpread = 'none';
      if (iframe.contentWindow) {
        // Gone with the frame.
        this.noticeMoves(iframe.contentWindow);
      }

      iframe.contentWindow!.postMessage({
        type: 'init',
        wasmUrl: '/assets/pdfium/pdfium.wasm',
        theme: this.isDarkTheme() ? 'dark' : 'light',
        locale: this.t.getActiveLang()
      }, location.origin);
      this.postSafeArea();

    } catch (err) {
      console.error('[EmbedPDF] FATAL:', err);
      this.messageService.add({
        severity: 'error',
        summary: this.t.translate('common.error'),
        detail: 'Failed to load Document Viewer. Check browser console for details.'
      });
    }
  }

  private handleEmbedPdfMessage(msg: EmbedPdfMessage): void {
    switch (msg.type) {
      case 'ready':
        this.docViewerReady.set(true);
        if (this.pendingPdfBuffer && this.embedPdfIframe?.contentWindow) {
          const buf = this.pendingPdfBuffer;
          this.pendingPdfBuffer = undefined;
          this.embedPdfIframe.contentWindow.postMessage(
            { type: 'load', buffer: buf, initialPage: this.initialPage },
            location.origin,
            [buf]
          );
        }
        break;
      case 'documentOpened':
        // Scroll to the page the user was on in book mode happens in the frame once layout is ready
        if (typeof msg.pageCount === 'number' && msg.pageCount > 0) {
          this.totalPages.set(msg.pageCount);
        }
        this.startDocProgressReleaseFallback();
        break;
      case 'documentError':
        console.error('[EmbedPDF] Document error:', msg.error);
        break;
      case 'saved':
        this.embedPdfSaveResolve?.(msg.buffer ?? null);
        this.embedPdfSaveResolve = undefined;
        break;
      case 'saveError':
        console.error('[EmbedPDF] Save error:', msg.error);
        this.embedPdfSaveResolve?.(null);
        this.embedPdfSaveResolve = undefined;
        break;
      case 'pageChange':
        if (this.viewerMode() === 'document' && this.suppressProgressSave) {
          const shouldRelease = this.pendingDocTargetPage == null || msg.pageNumber >= this.pendingDocTargetPage - 1;
          if (shouldRelease) {
            this.pendingDocTargetPage = null;
            this.releaseProgressPersistence();
          }
        }
        this.totalPages.set(msg.totalPages);
        if (this.isGoneTo(msg.pageNumber)) {
          this.onPageChange(msg.pageNumber);
        }
        break;
      case 'layoutChange':
        this.docSpread = msg.spread ?? this.docSpread;
        this.embedPdfIframe?.contentWindow?.postMessage({ type: 'scrollToPage', pageNumber: this.page(), behavior: 'instant' }, location.origin);
        break;
    }
  }

  private async saveEmbedPdfDocument(): Promise<boolean> {
    if (this.embedPdfSavePromise) return this.embedPdfSavePromise;
    this.embedPdfSavePromise = this.performEmbedPdfSave();

    try {
      return await this.embedPdfSavePromise;
    } finally {
      this.embedPdfSavePromise = undefined;
    }
  }

  private async performEmbedPdfSave(): Promise<boolean> {
    if (!this.embedPdfIframe?.contentWindow) return false;

    try {
      const buffer: ArrayBuffer | null = await new Promise((resolve) => {
        this.embedPdfSaveResolve = resolve;
        this.embedPdfIframe!.contentWindow!.postMessage({ type: 'save' }, location.origin);
        const timer = setTimeout(() => {
          if (this.embedPdfSaveResolve === resolve) {
            resolve(null);
            this.embedPdfSaveResolve = undefined;
          }
        }, 5000);
        this.embedPdfSaveTimer = timer;
      });

      if (this.embedPdfSaveTimer) {
        clearTimeout(this.embedPdfSaveTimer);
        this.embedPdfSaveTimer = undefined;
      }

      if (!buffer) return false;

      const headers: Record<string, string> = { 'Content-Type': 'application/pdf' };
      const uploadToken = this.authService.getInternalAccessToken();
      if (uploadToken) {
        headers['Authorization'] = `Bearer ${uploadToken}`;
      }

      const url = this.altBookType
        ? `${API_CONFIG.BASE_URL}/api/v1/books/${this.bookId}/content?bookType=${this.altBookType}`
        : `${API_CONFIG.BASE_URL}/api/v1/books/${this.bookId}/content`;

      const uploadResponse = await fetch(url, {
        method: 'PUT',
        headers,
        credentials: 'include',
        body: buffer
      });
      if (!uploadResponse.ok) {
        console.error('[EmbedPDF] Upload failed:', uploadResponse.status);
        return false;
      }
      this.updateSavedPdfCache(buffer);
      await this.cacheStorageService.delete(url);
      return true;
    } catch (err) {
      console.error('[EmbedPDF] Failed to save document:', err);
      return false;
    }
  }

  private updateSavedPdfCache(buffer: ArrayBuffer): void {
    const savedBuffer = buffer.slice(0);
    this.revokePdfBlobUrl();
    this.pdfBlobUrl = URL.createObjectURL(new Blob([savedBuffer], { type: 'application/pdf' }));
  }

  async saveDocument(): Promise<void> {
    if (this.viewerMode() !== 'document' || !this.embedPdfIframe) return;
    if (this.isSavingDocument()) return;

    this.isSavingDocument.set(true);
    try {
      const saved = await this.saveEmbedPdfDocument();
      this.messageService.add(saved ? {
        severity: 'success',
        summary: this.t.translate('common.success'),
        detail: this.t.translate('readerPdf.docViewer.changesSaved') || 'Changes saved successfully.'
      } : {
        severity: 'error',
        summary: this.t.translate('common.error'),
        detail: this.t.translate('readerPdf.docViewer.saveFailed') || 'Failed to save changes.'
      });
    } catch (err) {
      console.error('[PDF Reader] Manually saving document failed:', err);
      this.messageService.add({
        severity: 'error',
        summary: this.t.translate('common.error'),
        detail: this.t.translate('readerPdf.docViewer.saveFailed') || 'Failed to save changes.'
      });
    } finally {
      this.isSavingDocument.set(false);
    }
  }

  private async destroyDocViewerIframe(): Promise<void> {
    if (this.embedPdfMessageHandler) {
      window.removeEventListener('message', this.embedPdfMessageHandler);
      this.embedPdfMessageHandler = undefined;
    }

    if (this.embedPdfSaveTimer) {
      clearTimeout(this.embedPdfSaveTimer);
      this.embedPdfSaveTimer = undefined;
    }
    this.embedPdfSaveResolve?.(null);
    this.embedPdfSaveResolve = undefined;

    if (this.embedPdfIframe) {
      this.embedPdfIframe.remove();
      this.embedPdfIframe = null;
    }

    this.pendingPdfBuffer = undefined;
  }

  // --- Common viewer methods ---

  /** Whether the page that the viewer says it is on is one that someone went to. */
  private isGoneTo(page: number): boolean {
    return this.viewerMoves.isGoneTo(page) && !this.suppressProgressSave;
  }

  /** Anything that can move the pages, in a window: the one of the document viewer has events of its own. */
  private noticeMoves(target: Window): () => void {
    const moved = (event: Event) => {
      // Zooming and the like can have the viewer name another page. In the document viewer that is in a shadow tree. The button that was
      // clicked keeps the focus, so keys that are pressed then are for the pages.
      // SAFETY: all is optional, as it can be the window; an element of the viewer's own window is no instance of this one's Element.
      const [on] = event.composedPath() as Partial<Element>[];
      if (event.type === 'pointerdown' && on.closest?.(TOOLBARS)) {
        this.viewerMoves.sent();
      } else {
        this.viewerMoves.touched();
      }
    };
    const events = ['wheel', 'touchmove', 'pointerdown', 'keydown'];
    events.forEach(event => target.addEventListener(event, moved, {capture: true, passive: true}));
    return () => events.forEach(event => target.removeEventListener(event, moved, {capture: true}));
  }

  onPageChange(page: number | undefined, {isTurned = true} = {}): void {
    if (page == null || page === this.page() || !this.isInitialScrollDone()) {
      return;
    }
    this.page.set(page);
    if (isTurned) {
      this.progress.turned();
    }
    this.updateProgress();
    this.readingSessionService.updateProgress(page.toString(), percentageOf(page, this.totalPages()));
  }


  toggleDarkTheme(): void {
    this.isDarkTheme.update(v => !v);
    this.updateViewerSetting();
    // Sync theme with active viewer
    if (this.viewerMode() === 'book') {
      this.embedPdfBook.setTheme(this.isDarkTheme() ? 'dark' : 'light');
    } else if (this.embedPdfIframe?.contentWindow) {
      this.embedPdfIframe.contentWindow.postMessage(
        { type: 'setTheme', theme: this.isDarkTheme() ? 'dark' : 'light' },
        location.origin
      );
    }
  }

  private updateViewerSetting(): void {
    const bookSetting: BookSetting = {
      pdfSettings: {
        spread: this.spread,
        zoom: this.zoom(),
        scrollLayout: this.scrollLayout(),
        isDarkTheme: this.isDarkTheme(),
      }
    }
    this.bookService.updateViewerSetting(bookSetting, this.bookId).subscribe();
  }

  updateProgress(): void {
    this.persistProgress();
  }

  private persistProgress(force = false): void {
    if (this.suppressProgressSave && !force) return;
    this.progress.savePage(this.page(), percentageOf(this.page(), this.totalPages()));
  }

  /** The viewer has opened its page. */
  private releaseProgressPersistence(): void {
    this.clearDocProgressReleaseTimer();
    this.viewerMoves.sent();
    this.suppressProgressSave = false;
    this.persistProgress(true);
  }

  private startDocProgressReleaseFallback(): void {
    this.clearDocProgressReleaseTimer();
    this.docProgressReleaseTimer = setTimeout(() => {
      if (this.viewerMode() !== 'document') return;
      if (this.suppressProgressSave) {
        this.releaseProgressPersistence();
      }
    }, 1500);
  }

  private clearDocProgressReleaseTimer(): void {
    if (!this.docProgressReleaseTimer) return;
    clearTimeout(this.docProgressReleaseTimer);
    this.docProgressReleaseTimer = undefined;
  }

  ngOnDestroy(): void {
    if (this.initTimeout) clearTimeout(this.initTimeout);
    this.clearDocProgressReleaseTimer();
    if (this.pdfFetchAbortController) this.pdfFetchAbortController.abort();
    this.wakeLockService.disable();

    // Save progress via fetch+keepalive so it survives navigation
    this.saveProgressSync();
    this.progress.close();

    if (this.readingSessionService.isSessionActive()) {
      const currentPage = this.page();
      this.readingSessionService.endSession(currentPage.toString(), percentageOf(currentPage, this.totalPages()));
    }

    // Cannot await async export in ngOnDestroy — use cached annotation data
    this.persistAnnotationsSync();
    this.destroyBookViewer();
    this.destroyDocViewerIframe();

    document.removeEventListener('fullscreenchange', this.onFullscreenChange);
    this.movesCleanup?.();
    this.viewerMoves.stop();
    this.mouseCleanup?.();
    this.documentClickCleanup?.();
    this.keydownCleanup?.();
    this.touchCleanup?.();

    this.revokePdfBlobUrl();
    if (this.bookData?.startsWith('blob:')) {
      URL.revokeObjectURL(this.bookData);
    }

    this.pdfBookmarkService.reset();
  }

  private revokePdfBlobUrl(): void {
    if (this.pdfBlobUrl) {
      URL.revokeObjectURL(this.pdfBlobUrl);
      this.pdfBlobUrl = null;
    }
  }

  // --- Touch navigation ---

  private handleTouchEnd(e: TouchEvent): void {
    if (this.viewerMode() !== 'book' || this.moonReader.offer()) return;

    // Ignore touches on interactive elements
    const target = e.target instanceof Element ? e.target : (e.target as Node)?.parentElement;
    if (target instanceof Element && target.closest('.pdf-header-toolbar, .pdf-footer, .pdf-sidebar, .search-bar, .toolbar-overflow-menu, button, input, a')) return;

    const endX = e.changedTouches[0].clientX;
    const endY = e.changedTouches[0].clientY;
    const deltaX = endX - this.touchStartX;
    const deltaY = endY - this.touchStartY;
    const elapsed = Date.now() - this.touchStartTime;

    // Swipe detection: enough horizontal movement, more horizontal than vertical.
    // Skip if pan mode is active OR if on a phone to prevent accidental page turns during selection/navigation.
    const skipSwipe = this.isPhone() || this.isPanActive();

    if (!skipSwipe && this.touchMoveCount >= 3 && Math.abs(deltaX) > this.SWIPE_THRESHOLD && Math.abs(deltaX) > Math.abs(deltaY) * 1.5) {
      this.ngZone.run(() => {
        if (deltaX < 0) {
          this.goToNextPage();
        } else {
          this.goToPreviousPage();
        }
      });
      return;
    }

    // Tap detection: short duration, minimal movement
    if (elapsed < this.TAP_MAX_DURATION && this.touchMoveCount < 3) {
      const screenWidth = window.innerWidth;
      const tapX = this.touchStartX;

      this.ngZone.run(() => {
        // On phones, disable tap-to-change-page zones to prevent accidental navigation.
        // Taps will only toggle the chrome.
        if (!this.isPhone() && tapX < screenWidth * this.TAP_ZONE_RATIO) {
          // Left zone: previous page
          this.goToPreviousPage();
        } else if (!this.isPhone() && tapX > screenWidth * (1 - this.TAP_ZONE_RATIO)) {
          // Right zone: next page
          this.goToNextPage();
        } else {
          // Center zone (or any zone on phone): toggle chrome
          this.visibilityManager.togglePinned();
        }
      });
    }
  }

  // --- Toolbar overflow menu ---

  toggleToolbarOverflow(): void {
    this.isToolbarOverflowOpen.update(v => !v);
    if (this.isToolbarOverflowOpen()) {
      afterNextRender(() => this.overflowMenuRef()?.nativeElement.focus(), { injector: this.injector });
    }
  }

  closeToolbarOverflow(): void {
    this.isToolbarOverflowOpen.set(false);
  }

  onCloseReaderPointerDown(event: PointerEvent): void {
    if (event.pointerType === 'mouse') return;
    event.preventDefault();
    this.requestCloseReader();
  }

  onCloseReaderClick(event?: Event): void {
    event?.preventDefault();
    this.requestCloseReader();
  }

  // --- Fullscreen ---

  toggleFullscreen(): void {
    if (!document.fullscreenElement) {
      document.documentElement.requestFullscreen?.();
    } else {
      document.exitFullscreen?.();
    }
  }

  @HostListener('window:resize')
  onWindowResize(): void {
    this.visibilityManager.updateWindowHeight(window.innerHeight);
    // A phone's browser changes only the height, while someone scrolls.
    if (window.innerWidth !== this.windowWidth) {
      this.windowWidth = window.innerWidth;
      this.viewerMoves.sent();
    }
    this.postSafeArea();
  }

  private postSafeArea(): void {
    const iframe = this.embedPdfIframe;
    if (!iframe?.contentWindow) return;
    const style = getComputedStyle(iframe);
    const [top, right, left] = ['top', 'right', 'left'].map(side => style.getPropertyValue(`--safe-edge-${side}`));
    iframe.contentWindow.postMessage({type: 'safeArea', top, right, left}, location.origin);
  }

  private readonly onFullscreenChange = (): void => {
    this.isFullscreen.set(!!document.fullscreenElement);
  };

  // --- Footer page navigation ---

  goToFirstPage(): void {
    this.goToPage(1, 'smooth');
  }

  goToPreviousPage(): void {
    if (this.page() > 1) {
      this.turnPage(-1);
    }
  }

  goToNextPage(): void {
    if (this.page() < this.totalPages()) {
      this.turnPage(1);
    }
  }

  private turnPage(direction: 1 | -1): void {
    const spread = this.viewerMode() === 'book' ? this.spreadMode() : this.docSpread;
    this.goToPage(turnedPage(this.page(), direction, this.totalPages(), spread), 'smooth');
  }

  goToLastPage(): void {
    this.goToPage(this.totalPages(), 'smooth');
  }

  onSliderChange(event: Event): void {
    this.goToPage(+(event.target as HTMLInputElement).value);
  }

  /** @param isTurned whether someone wants to read there, and not only the reader goes there by itself */
  private goToPage(page: number, behavior: 'instant' | 'smooth' = 'instant', {isTurned = true} = {}): void {
    this.viewerMoves.sent();
    this.timesSent++;
    this.initialPage = page;
    if (this.pendingDocTargetPage !== null) {
      this.pendingDocTargetPage = page;
    }
    if (!this.isInitialScrollDone()) {
      this.page.set(page);
      return;
    }
    if (this.viewerMode() === 'book') {
      this.embedPdfBook.scrollToPage(page, behavior);
    } else if (this.embedPdfIframe?.contentWindow) {
      this.embedPdfIframe.contentWindow.postMessage({ type: 'scrollToPage', pageNumber: page }, location.origin);
    }
    this.onPageChange(page, {isTurned});
  }

  onGoToPage(): void {
    const input = this.goToPageInput();
    if (input && input >= 1 && input <= this.totalPages()) {
      this.goToPage(input, 'smooth');
      this.goToPageInput.set(null);
    }
  }

  private requestCloseReader(): void {
    if (this.isClosingReader()) return;
    this.isClosingReader.set(true);
    void this.closeReader();
  }

  closeReader = async (): Promise<void> => {
    if (this.closeReaderPromise) return this.closeReaderPromise;
    this.closeReaderPromise = this.performCloseReader();
    return this.closeReaderPromise;
  }

  private async performCloseReader(): Promise<void> {
    try {
      try {
        if (this.viewerMode() === 'document' && this.embedPdfIframe) {
          await this.saveEmbedPdfDocument();
          await this.destroyDocViewerIframe();
        } else {
          await this.persistAnnotations();
        }
      } catch (e) {
        console.error('[PDF Reader] Error saving on close:', e);
      }
      if (this.readingSessionService.isSessionActive()) {
        const currentPage = this.page();
        this.readingSessionService.endSession(currentPage.toString(), percentageOf(currentPage, this.totalPages()));
      }
      // Navigate back within the SPA; fall back to home if there's no history
      if (window.history.length > 1) {
        this.location.back();
      } else {
        this.router.navigate(['/']);
      }
    } finally {
      this.resetCloseReaderState();
    }
  }

  private resetCloseReaderState(): void {
    this.closeReaderPromise = null;
    this.isClosingReader.set(false);
  }

  private getBookData(
    bookId: string,
    fileType: string | undefined,
  ): Observable<string> {
    const uri = fileType
      ? `${API_CONFIG.BASE_URL}/api/v1/books/${bookId}/content?bookType=${fileType}`
      : `${API_CONFIG.BASE_URL}/api/v1/books/${bookId}/content`;
    if (!this.localSettingsService.get().cacheStorageEnabled) return of(uri);
    return from(this.cacheStorageService.getCache(uri)).pipe(
      switchMap(res => res.blob()),
      map(blob => URL.createObjectURL(blob))
    )
  }

  private persistAnnotations(): Promise<void> {
    this.annotationSaving = this.annotationSaving.then(() => this.saveAnnotationChanges());
    return this.annotationSaving;
  }

  private async saveAnnotationChanges(): Promise<void> {
    if (!this.annotationsLoaded || !this.bookId || this.viewerMode() === 'document' || this.annotationChanges.isEmpty) return;

    // What is done during the export needn't be in it.
    const changes = this.annotationChanges.take();
    try {
      const items = this.filterAndDeduplicateAnnotations(await this.embedPdfBook.exportAnnotations());
      this.lastAnnotations = items;
      const response = await this.sendAnnotations(changes, items);
      if (response.ok) {
        this.savesAllAnnotations = false;
        // Whether the phone has to download the PDF again.
        void this.queryClient.invalidateQueries({queryKey: moonSyncQueryKeys.bookLinks(this.bookId)});
        return;
      }
      // Someone replaced them with the old format meanwhile. But those that couldn't be loaded would be lost.
      if (response.status === 409 && !this.hasFailedToLoad) this.savesAllAnnotations = true;
      console.error('[PDF Annotations] Save failed:', response.status);
    } catch (err) {
      console.error('[PDF Annotations] Failed to save annotations:', err);
    }
    this.annotationChanges.putBack(changes);
  }

  private persistAnnotationsSync(): void {
    if (!this.bookId || this.annotationChanges.isEmpty) return;
    this.sendAnnotations(this.annotationChanges.take(), this.lastAnnotations, true)
      .catch((err: unknown) => { console.error('[PDF Annotations Sync] Sync save failed:', err); });
  }

  /**
   * Uses raw fetch() instead of HttpClient so the auth interceptor cannot trigger forceLogout() on an expired token during viewer-mode switches.
   */
  private sendAnnotations(changes: ReturnType<AnnotationChanges['take']>, items: AnnotationTransferItem[], keepalive = false): Promise<Response> {
    const headers: Record<string, string> = { 'Content-Type': 'application/json' };
    const token = this.authService.getInternalAccessToken();
    if (token) {
      headers['Authorization'] = `Bearer ${token}`;
    }
    return fetch(`${API_CONFIG.BASE_URL}/api/v1/pdf-annotations/book/${this.bookId}`, {
      method: this.savesAllAnnotations ? 'PUT' : 'PATCH',
      headers,
      credentials: 'include',
      body: JSON.stringify(this.savesAllAnnotations ? { data: serializeAnnotations(items) } : toRequest(changes, items)),
      keepalive,
      // Closing the reader waits for this. What wasn't saved then is sent once more when the page goes.
      signal: AbortSignal.timeout(SAVE_TIMEOUT),
    });
  }

  private cacheAnnotationData(): void {
    this.embedPdfBook.exportAnnotations().then(allItems => {
      this.lastAnnotations = this.filterAndDeduplicateAnnotations(allItems);
    }).catch(() => { /* fire-and-forget */ });
  }

  private saveProgressSync(): void {
    const currentPage = this.page();
    const total = this.totalPages();
    // Before the PDF is open there is no page that anyone has seen.
    if (!this.bookId || !currentPage || total === 0 || !this.progress.savesOnClose(currentPage)) return;
    const percentage = percentageOf(currentPage, total);
    const body: Record<string, unknown> = {
      bookId: this.bookId,
      pdfProgress: { page: currentPage, percentage }
    };
    if (this.bookFileId) {
      body['fileProgress'] = {
        bookFileId: this.bookFileId,
        positionData: String(currentPage),
        progressPercent: percentage
      };
    }
    const url = `${API_CONFIG.BASE_URL}/api/v1/books/progress`;
    const headers: Record<string, string> = { 'Content-Type': 'application/json' };
    const progressToken = this.authService.getInternalAccessToken();
    if (progressToken) {
      headers['Authorization'] = `Bearer ${progressToken}`;
    }
    console.info('[PDF Progress Sync] Sending progress sync request');
    fetch(url, {
      method: 'POST',
      headers,
      credentials: 'include',
      body: JSON.stringify(body),
      keepalive: true,
    }).catch(() => { /* fire-and-forget */ });
  }

  private filterAndDeduplicateAnnotations(allItems: AnnotationTransferItem[]): AnnotationTransferItem[] {
    const seenIds = new Set<string>();
    const allowedSubtypes = new Set([1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 15]);

    const filtered = allItems.filter(item => {
      const ann = item.annotation;
      const id = ann?.id;
      if (!id || seenIds.has(id)) return false;

      // Strict whitelist check
      const type = ann?.type as number;
      if (!allowedSubtypes.has(type)) return false;

      // Only allow if it's in our DB-tracked set (for sync)
      if (!this.dbAnnotationIds.has(id)) {
        // console.warn(`[PDF Annotations] Filtered out unknown ID: ${id} (type: ${type})`);
        return false;
      }

      seenIds.add(id);
      return true;
    });

    return filtered;
  }

  private normalizeZoom(zoom: string): string {
    const map: Record<string, string> = {
      'page-fit': 'fit-page',
      'page-width': 'fit-width',
    };
    const mapped = map[zoom] ?? zoom;
    // Ensure numerical zoom has % suffix for EmbedPDF
    if (mapped && /^\d+$/.test(mapped)) {
      return mapped + '%';
    }
    return mapped;
  }
}
