import {provideHttpClient} from '@angular/common/http';
import {HttpTestingController, provideHttpClientTesting, type TestRequest} from '@angular/common/http/testing';
import {TestBed} from '@angular/core/testing';
import {QueryClient} from '@tanstack/angular-query';
import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest';

import {ResetProgressTypes} from '../../../shared/constants/reset-progress-type';
import {Book, ReadStatus} from '../model/book.model';
import {BOOKS_QUERY_KEY} from './book-query-keys';
import {BookPatchService} from './book-patch.service';
import {shelfQueryKeys} from '../../shelf/data/shelf-query-keys';

function buildBook(id: number, overrides: Partial<Book> = {}): Book {
  return {
    id,
    libraryId: 1,
    libraryName: 'Library',
    ...overrides,
  };
}

describe('BookPatchService', () => {
  let service: BookPatchService;
  let httpTestingController: HttpTestingController;
  let queryClient: QueryClient;

  beforeEach(() => {
    queryClient = new QueryClient();

    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        BookPatchService,
        {provide: QueryClient, useValue: queryClient},
      ],
    });

    service = TestBed.inject(BookPatchService);
    httpTestingController = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    httpTestingController.verify();
    queryClient.clear();
    TestBed.resetTestingModule();
  });

  function cachedBook(id: number): Book {
    return queryClient.getQueryData<Book[]>(BOOKS_QUERY_KEY)!.find(book => book.id === id)!;
  }

  it('posts PDF progress with file progress and patches the cached book', () => {
    queryClient.setQueryData<Book[]>(BOOKS_QUERY_KEY, [buildBook(11, {pdfProgress: {page: 1, percentage: 2}})]);

    service.savePdfProgress(11, 23, 74, 88).subscribe();

    const request = httpTestingController.expectOne(req => req.url.endsWith('/api/v1/books/progress'));
    expect(request.request.method).toBe('POST');
    expect(request.request.body).toEqual({
      bookId: 11,
      pdfProgress: {
        page: 23,
        percentage: 74,
      },
      fileProgress: {
        bookFileId: 88,
        positionData: '23',
        progressPercent: 74,
      },
    });
    request.flush(null);

    expect(cachedBook(11).pdfProgress).toEqual({page: 23, percentage: 74});
  });

  it('deduplicates identical EPUB progress updates before posting', () => {
    queryClient.setQueryData<Book[]>(BOOKS_QUERY_KEY, [buildBook(7)]);

    service.saveEpubProgress(7, 'epubcfi(/6/2)', 'chapter-1.xhtml', 15, 31);
    service.saveEpubProgress(7, 'epubcfi(/6/2)', 'chapter-1.xhtml', 15, 31);

    const request = httpTestingController.expectOne(req => req.url.endsWith('/api/v1/books/progress'));
    expect(request.request.body).toEqual({
      bookId: 7,
      epubProgress: {
        cfi: 'epubcfi(/6/2)',
        href: 'chapter-1.xhtml',
        percentage: 15,
      },
      fileProgress: {
        bookFileId: 31,
        positionData: 'epubcfi(/6/2)',
        positionHref: 'chapter-1.xhtml',
        progressPercent: 15,
      },
    });
    request.flush(null);

    httpTestingController.expectNone(req => req.url.endsWith('/api/v1/books/progress'));
    expect(cachedBook(7).epubProgress).toEqual({cfi: 'epubcfi(/6/2)', percentage: 15});
  });

  it('saves the same place once more when that is asked for, and says when it is saved', async () => {
    service.saveEpubProgress(7, 'epubcfi(/6/2)', 'chapter-1.xhtml', 15, 31);
    httpTestingController.expectOne(req => req.url.endsWith('/api/v1/books/progress')).flush(null);
    let isSaved = false;

    const saving = service.saveEpubProgressAgain(7, 'epubcfi(/6/2)', 'chapter-1.xhtml', 15, 31).then(() => isSaved = true);

    const request = httpTestingController.expectOne(req => req.url.endsWith('/api/v1/books/progress'));
    expect(request.request.body).toMatchObject({epubProgress: {cfi: 'epubcfi(/6/2)'}, fileProgress: {bookFileId: 31}});
    await Promise.resolve();
    expect(isSaved).toBe(false);
    request.flush(null);
    await saving;
  });

  describe('saving e-book progress', () => {
    const turnTo = (page: number, bookId = 7, bookFileId = bookId * 10) =>
      service.saveEpubProgress(bookId, `page ${page}`, 'chapter-1.xhtml', page, bookFileId);
    const nextSave = () => httpTestingController.expectOne(req => req.url.endsWith('/api/v1/books/progress'));
    const expectNoSave = () => httpTestingController.expectNone(req => req.url.endsWith('/api/v1/books/progress'));
    const placeOf = (request: TestRequest) => (request.request.body as {epubProgress: {cfi: string}}).epubProgress.cfi;
    const serverIsDown = {status: 503, statusText: 'Service Unavailable'};

    beforeEach(() => {
      queryClient.setQueryData<Book[]>(BOOKS_QUERY_KEY, [buildBook(7), buildBook(8)]);
      vi.useFakeTimers();
    });

    afterEach(() => {
      vi.useRealTimers();
    });

    it('goes on after a save that failed', () => {
      turnTo(1);
      nextSave().flush(null, serverIsDown);

      turnTo(2);

      const save = nextSave();
      expect(placeOf(save)).toBe('page 2');
      save.flush(null);
      expect(cachedBook(7).epubProgress).toEqual({cfi: 'page 2', percentage: 2});
    });

    it('saves the last page that was turned to while another save was on its way', () => {
      turnTo(1);
      const first = nextSave();
      turnTo(2);
      turnTo(3);
      expectNoSave();

      first.flush(null);

      const last = nextSave();
      expect(placeOf(last)).toBe('page 3');
      last.flush(null);
      expect(cachedBook(7).epubProgress).toEqual({cfi: 'page 3', percentage: 3});
    });

    it('saves that page also when the save before it failed', () => {
      turnTo(1);
      const first = nextSave();
      turnTo(2);

      first.flush(null, serverIsDown);

      const last = nextSave();
      expect(placeOf(last)).toBe('page 2');
      last.flush(null);
      vi.advanceTimersByTime(300_000);
      expectNoSave();
    });

    it('saves the page someone turned back to while the one after it was on its way', () => {
      turnTo(1);
      nextSave().flush(null);
      turnTo(2);
      const second = nextSave();
      turnTo(1);

      second.flush(null);

      const last = nextSave();
      expect(placeOf(last)).toBe('page 1');
      last.flush(null);
    });

    it('tries a failed save again until the server is back', () => {
      turnTo(1);
      nextSave().flush(null, serverIsDown);
      expectNoSave();
      vi.advanceTimersByTime(2_000);
      nextSave().error(new ProgressEvent('error'));
      vi.advanceTimersByTime(5_000);

      const save = nextSave();
      expect(placeOf(save)).toBe('page 1');
      save.flush(null);
      vi.advanceTimersByTime(300_000);

      expectNoSave();
      expect(cachedBook(7).epubProgress).toEqual({cfi: 'page 1', percentage: 1});
    });

    it('gives up a failed save for a newer page', () => {
      turnTo(1);
      nextSave().flush(null, serverIsDown);

      turnTo(2);
      nextSave().flush(null);
      vi.advanceTimersByTime(300_000);

      expectNoSave();
    });

    it('gives up after about two minutes: by then someone can have read on elsewhere', () => {
      turnTo(1);
      nextSave().flush(null, serverIsDown);
      let tries = 0;
      for (let seconds = 0; seconds < 600; seconds++) {
        vi.advanceTimersByTime(1000);
        httpTestingController.match(req => req.url.endsWith('/api/v1/books/progress')).forEach(save => {
          tries++;
          expect(seconds).toBeLessThan(150);
          save.flush(null, serverIsDown);
        });
      }
      expect(tries).toBe(6);

      turnTo(1);
      expect(placeOf(nextSave()), 'it is still not saved').toBe('page 1');
    });

    it('never sends an old page after the browser was asleep', () => {
      turnTo(1);
      nextSave().flush(null, serverIsDown);
      vi.setSystemTime(Date.now() + 8 * 3_600_000);
      vi.advanceTimersByTime(300_000);
      expectNoSave();

      turnTo(2);
      const onItsWay = nextSave();
      turnTo(3);
      vi.setSystemTime(Date.now() + 8 * 3_600_000);
      onItsWay.error(new ProgressEvent('error'));
      vi.advanceTimersByTime(300_000);
      expectNoSave();

      turnTo(4);
      const answeredLate = nextSave();
      turnTo(5);
      vi.setSystemTime(Date.now() + 8 * 3_600_000);
      answeredLate.flush(null);
      expectNoSave();

      turnTo(5);
      expect(placeOf(nextSave()), 'but a page someone turns to').toBe('page 5');
    });

    it('lets the files of a book share one place, and the newest win', () => {
      turnTo(10, 7, 70);
      nextSave().flush(null, serverIsDown);

      turnTo(30, 7, 71);
      const save = nextSave();
      expect(placeOf(save)).toBe('page 30');
      save.flush(null);
      vi.advanceTimersByTime(300_000);
      expectNoSave();
    });

    it('forgets a page that waits when the book\'s progress is reset', () => {
      turnTo(1);
      nextSave().flush(null, serverIsDown);

      service.resetProgress(7, ResetProgressTypes.GRIMMORY).subscribe();
      httpTestingController.expectOne(req => req.url.endsWith('/reset-progress')).flush([]);
      vi.advanceTimersByTime(300_000);

      expectNoSave();
    });

    it('forgets also a page that is on its way when the progress is reset, if it fails', () => {
      turnTo(1);
      const save = nextSave();
      turnTo(2);
      service.forgetEpubProgress([7]);

      save.flush(null, serverIsDown);
      vi.advanceTimersByTime(300_000);
      expectNoSave();

      turnTo(2);
      expect(placeOf(nextSave()), 'read again after that').toBe('page 2');
    });

    it('doesn\'t wait forever for a save that is never answered', () => {
      turnTo(1);
      nextSave();
      turnTo(2);
      vi.advanceTimersByTime(29_000);
      expectNoSave();
      vi.advanceTimersByTime(2_000);

      expect(placeOf(nextSave())).toBe('page 2');
    });

    describe('when a book is opened again', () => {
      const onServer = {cfi: 'page 10', percentage: 10};
      const open = (load = () => Promise.resolve(buildBook(7, {epubProgress: onServer}))) => service.loadAtLastPage(7, load);

      it('opens it where the server says when everything is saved', async () => {
        expect((await open()).epubProgress).toEqual(onServer);

        turnTo(10);
        nextSave().flush(null);
        expect((await open()).epubProgress).toEqual(onServer);
      });

      it('opens it at a page that couldn\'t be saved yet, and saves that at once', async () => {
        turnTo(20);
        nextSave().flush(null, serverIsDown);

        const book = open();
        const save = nextSave();
        expect(placeOf(save)).toBe('page 20');
        save.flush(null, serverIsDown);

        expect((await book).epubProgress).toEqual({cfi: 'page 20', percentage: 20});
        vi.advanceTimersByTime(2_000);
        nextSave().flush(null);
      });

      it('opens it at the last page also when that is saved while the book loads', async () => {
        turnTo(19);
        const first = nextSave();
        turnTo(20);

        const book = await open(() => {
          first.flush(null);
          nextSave().flush(null);
          return Promise.resolve(buildBook(7, {epubProgress: onServer}));
        });

        expect(book.epubProgress).toEqual({cfi: 'page 20', percentage: 20});
      });

      it('opens it at that page also when another book was read in between', async () => {
        turnTo(20);
        nextSave().flush(null, serverIsDown);
        turnTo(5, 8);
        nextSave().flush(null);

        const book = await open(() => {
          nextSave().flush(null);
          return Promise.resolve(buildBook(7, {epubProgress: onServer}));
        });

        expect(book.epubProgress).toEqual({cfi: 'page 20', percentage: 20});
      });

      it('goes by the server when the page was given up or reset meanwhile', async () => {
        for (const meanwhile of [
          () => service.forgetEpubProgress([7]),
          () => {
            vi.setSystemTime(Date.now() + 8 * 3_600_000);
            vi.advanceTimersByTime(60_000);
          },
        ]) {
          turnTo(20);
          nextSave().flush(null, serverIsDown);
          const book = await open(() => {
            nextSave().flush(null, serverIsDown);
            meanwhile();
            return Promise.resolve(buildBook(7, {epubProgress: onServer}));
          });
          expect(book.epubProgress).toEqual(onServer);
        }
      });

      it('uses up no retry', async () => {
        turnTo(20);
        nextSave().flush(null, serverIsDown);
        for (let i = 0; i < 10; i++) {
          const book = open();
          nextSave().flush(null, serverIsDown);
          await book;
        }
        vi.advanceTimersByTime(5_000);

        expect(placeOf(nextSave())).toBe('page 20');
      });
    });

    it('doesn\'t save the same page again that was saved', () => {
      turnTo(1);
      nextSave().flush(null);
      turnTo(1);
      expectNoSave();
    });

    it.each([400, 401, 403])('doesn\'t try again what the server refused: %d', status => {
      turnTo(1);
      nextSave().flush(null, {status, statusText: 'No'});
      vi.advanceTimersByTime(300_000);
      expectNoSave();

      turnTo(2);
      nextSave().flush(null);
    });

    it('doesn\'t let one book wait for another', () => {
      turnTo(1, 7);
      const first = nextSave();
      turnTo(2, 7);
      turnTo(5, 8);
      const other = nextSave();
      expect(placeOf(other)).toBe('page 5');
      other.flush(null);

      first.flush(null);

      const last = nextSave();
      expect(placeOf(last)).toBe('page 2');
      last.flush(null);
    });
  });

  it('clears only kobo progress on a kobo reset, ignoring the fabricated status fields', () => {
    queryClient.setQueryData<Book[]>(BOOKS_QUERY_KEY, [
      buildBook(1, {
        koboProgress: {percentage: 40},
        epubProgress: {cfi: 'epubcfi(/6/2)', percentage: 15},
        readStatus: ReadStatus.READING,
        lastReadTime: '2026-02-01T00:00:00Z',
      }),
    ]);

    service.resetProgress([1], ResetProgressTypes.KOBO).subscribe();

    const request = httpTestingController.expectOne(req => req.url.endsWith('/api/v1/books/reset-progress'));
    expect(request.request.method).toBe('POST');
    expect(request.request.params.get('type')).toBe(ResetProgressTypes.KOBO);
    expect(request.request.body).toEqual([1]);
    request.flush([
      {bookId: 1, readStatus: null, readStatusModifiedTime: null, dateFinished: null},
    ]);

    const book = cachedBook(1);
    expect(book.koboProgress).toBeUndefined();
    expect(book.epubProgress).toEqual({cfi: 'epubcfi(/6/2)', percentage: 15});
    expect(book.readStatus).toBe(ReadStatus.READING);
    expect(book.lastReadTime).toBe('2026-02-01T00:00:00Z');
  });

  it('clears reading progress and applies the returned status on a grimmory reset', () => {
    queryClient.setQueryData<Book[]>(BOOKS_QUERY_KEY, [
      buildBook(1, {
        epubProgress: {cfi: 'epubcfi(/6/2)', percentage: 15},
        koboProgress: {percentage: 40},
        readStatus: ReadStatus.READ,
        dateFinished: '2026-01-01',
        lastReadTime: '2026-02-01T00:00:00Z',
      }),
    ]);

    service.resetProgress([1], ResetProgressTypes.GRIMMORY).subscribe();

    const request = httpTestingController.expectOne(req => req.url.endsWith('/api/v1/books/reset-progress'));
    expect(request.request.params.get('type')).toBe(ResetProgressTypes.GRIMMORY);
    request.flush([
      {bookId: 1, readStatus: ReadStatus.UNREAD, readStatusModifiedTime: '2026-03-01T00:00:00Z', dateFinished: null},
    ]);

    const book = cachedBook(1);
    expect(book.epubProgress).toBeUndefined();
    expect(book.koboProgress).toEqual({percentage: 40});
    expect(book.readStatus).toBe(ReadStatus.UNREAD);
    expect(book['readStatusModifiedTime']).toBe('2026-03-01T00:00:00Z');
    expect(book.dateFinished).toBeNull();
    expect(book.lastReadTime).toBeUndefined();
  });

  it('updates cached date finished after the backend accepts the change', () => {
    queryClient.setQueryData<Book[]>(BOOKS_QUERY_KEY, [buildBook(5, {dateFinished: '2026-01-01'})]);

    service.updateDateFinished(5, '2026-03-10').subscribe();

    const request = httpTestingController.expectOne(req => req.url.endsWith('/api/v1/books/progress'));
    expect(request.request.method).toBe('POST');
    expect(request.request.body).toEqual({
      bookId: 5,
      dateFinished: '2026-03-10',
    });
    request.flush(null);

    expect(cachedBook(5).dateFinished).toBe('2026-03-10');
  });

  it('updates the read status for multiple books and patches cached fields', () => {
    queryClient.setQueryData<Book[]>(BOOKS_QUERY_KEY, [buildBook(1), buildBook(2)]);

    service.updateBookReadStatus([1, 2], ReadStatus.READ).subscribe();

    const request = httpTestingController.expectOne(req => req.url.endsWith('/api/v1/books/status'));
    expect(request.request.method).toBe('POST');
    expect(request.request.body).toEqual({
      bookIds: [1, 2],
      status: ReadStatus.READ,
    });
    request.flush([
      {bookId: 1, readStatus: ReadStatus.READ, readStatusModifiedTime: '2026-03-04T00:00:00Z', dateFinished: '2026-03-04'},
      {bookId: 2, readStatus: ReadStatus.READ, readStatusModifiedTime: '2026-03-05T00:00:00Z', dateFinished: '2026-03-05'},
    ]);

    expect(cachedBook(1)).toMatchObject({readStatus: ReadStatus.READ, dateFinished: '2026-03-04'});
    expect(cachedBook(2)).toMatchObject({readStatus: ReadStatus.READ, dateFinished: '2026-03-05'});
  });

  it('refreshes shelf counts after changing book membership', () => {
    queryClient.setQueryData(shelfQueryKeys.shelves(), []);

    service.updateBookShelves(new Set([1]), new Set([7]), new Set()).subscribe();

    httpTestingController.expectOne(req => req.url.endsWith('/api/v1/books/shelves')).flush([]);

    expect(queryClient.getQueryState(shelfQueryKeys.shelves())?.isInvalidated).toBe(true);
  });
});
