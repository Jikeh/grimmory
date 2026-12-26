import {ComponentFixture, TestBed} from '@angular/core/testing';
import {provideRouter, Router} from '@angular/router';
import {QueryClient} from '@tanstack/angular-query';
import {beforeEach, describe, expect, it, vi} from 'vitest';

import {createAuthServiceStub, createQueryClientHarness, flushQueryAsync} from '../../../../core/testing/query-testing';
import {getTranslocoModule} from '../../../../core/testing/transloco-testing';
import {AuthService} from '../../../../shared/service/auth.service';
import {UrlHelperService} from '../../../../shared/service/url-helper.service';
import {moonSyncQueryKeys} from '../../../moon-sync/data/moon-sync-query-keys';
import {UserService} from '../../../settings/user-management/user.service';
import {BookSummary} from '../../data/book-response.models';
import {BookCardComponent, bookCardCoverSrc} from './book-card.component';

function makeBook(overrides: Partial<BookSummary> = {}): BookSummary {
  return {
    id: 1,
    libraryId: 1,
    libraryName: 'Library',
    metadata: {
      bookId: 1,
      title: 'The Warden',
      authors: ['Anthony Trollope'],
      allMetadataLocked: false,
    },
    primaryFile: {id: 10, bookId: 1, book: true, folderBased: false, bookType: 'EPUB'},
    ...overrides,
  };
}

function audiobookFile() {
  return {id: 10, bookId: 1, book: true, folderBased: false, bookType: 'AUDIOBOOK' as const};
}

describe('BookCardComponent', () => {
  let fixture: ComponentFixture<BookCardComponent>;
  let host: HTMLElement;
  let router: Router;

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [BookCardComponent, getTranslocoModule()],
      providers: [
        ...createQueryClientHarness().providers,
        provideRouter([{path: '**', children: []}]),
        {provide: AuthService, useValue: createAuthServiceStub()},
        {provide: UserService, useValue: {}},
        {
          provide: UrlHelperService,
          useValue: {
            getThumbnailUrl: (id: number) => `/thumb/${id}`,
            getAudiobookThumbnailUrl: (id: number) => `/audio-thumb/${id}`,
          },
        },
      ],
    });

    fixture = TestBed.createComponent(BookCardComponent);
    host = fixture.nativeElement as HTMLElement;
    router = TestBed.inject(Router);
  });

  function progressWidth(book: BookSummary): string | undefined {
    fixture.componentRef.setInput('book', book);
    fixture.detectChanges();
    return host.querySelector<HTMLElement>('[data-testid="progress"] i')?.style.width;
  }

  it('shows the progress of the file it is showing', () => {
    expect(progressWidth(makeBook({
      epubProgress: {cfi: null, href: null, contentSourceProgressPercent: null, percentage: 30, ttsPositionCfi: null},
      pdfProgress: {page: 1, percentage: 50},
      koreaderProgress: {percentage: 42},
    }))).toBe('30%');
    expect(progressWidth(makeBook({
      primaryFile: audiobookFile(),
      audiobookProgress: {positionMs: 1000, trackIndex: null, trackPositionMs: null, percentage: 82},
    }))).toBe('82%');
    expect(progressWidth(makeBook({koreaderProgress: {percentage: 42}, koboProgress: {percentage: 12}}))).toBe('42%');
    expect(progressWidth(makeBook({primaryFile: audiobookFile(), koreaderProgress: {percentage: 42}})))
      .toBeUndefined();
    expect(progressWidth(makeBook())).toBeUndefined();
  });

  it('shows an icon when syncing the book, or one of the series, with Moon+ has a warning', async () => {
    const isMarked = async (book: BookSummary) => {
      fixture.componentRef.setInput('book', book);
      await flushQueryAsync(2);
      return host.querySelector('[role=img][aria-label^="Moon+"]') !== null;
    };
    TestBed.inject(QueryClient).setQueryData(moonSyncQueryKeys.warnings(), {general: [], books: [{id: 1, kind: 'PULL_FAILED', bookId: 2}]});

    expect(await isMarked(makeBook())).toBe(false);
    expect(await isMarked(makeBook({id: 2}))).toBe(true);
    expect(await isMarked(makeBook({seriesBookIds: [1, 2]}))).toBe(true);
    expect(await isMarked(makeBook({seriesBookIds: [1, 3]}))).toBe(false);
  });

  it('uses client-side navigation for an ordinary link click', () => {
    fixture.componentRef.setInput('book', makeBook());
    const navigate = vi.spyOn(router, 'navigate').mockResolvedValue(true);
    const event = new MouseEvent('click', {button: 0, cancelable: true});

    (fixture.componentInstance as unknown as {openDetails(event: MouseEvent): void}).openDetails(event);

    expect(event.defaultPrevented).toBe(true);
    expect(navigate).toHaveBeenCalledWith(['/book', 1]);
  });

  it('opens the menu on a long press and swallows the click that follows', () => {
    vi.useFakeTimers();
    fixture.componentRef.setInput('book', makeBook());
    fixture.detectChanges();
    const navigate = vi.spyOn(router, 'navigate').mockResolvedValue(true);
    const requested = vi.fn();
    fixture.componentInstance.menuRequested.subscribe(requested);
    const press = new MouseEvent('pointerdown', {bubbles: true});
    Object.defineProperty(press, 'pointerType', {value: 'touch'});

    host.querySelector('[data-testid="slot"]')!.dispatchEvent(press);
    vi.advanceTimersByTime(500);
    const click = new MouseEvent('click', {bubbles: true, cancelable: true, button: 0});
    host.querySelector('a')!.dispatchEvent(click);
    vi.useRealTimers();

    expect(requested).toHaveBeenCalledTimes(1);
    expect(click.defaultPrevented).toBe(true);
    expect(navigate).not.toHaveBeenCalled();
  });
});

describe('bookCardCoverSrc', () => {
  const urlHelper = {
    getThumbnailUrl: (id: number) => `/thumb/${id}`,
    getAudiobookThumbnailUrl: (id: number) => `/audio-thumb/${id}`,
  } as UrlHelperService;

  it('picks the artwork for the file it is given', () => {
    const book = makeBook();
    expect(bookCardCoverSrc(book, book.primaryFile, urlHelper)).toBe('/thumb/1');
    expect(bookCardCoverSrc(book, audiobookFile(), urlHelper)).toBe('/audio-thumb/1');
    expect(bookCardCoverSrc(book, undefined, urlHelper)).toBe('/thumb/1');
  });
});
