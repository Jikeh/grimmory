import {inject, Service} from '@angular/core';
import {HttpClient, HttpParams} from '@angular/common/http';
import {lastValueFrom, Observable} from 'rxjs';
import {tap} from 'rxjs/operators';
import {Book, BookFileProgress, ReadStatus} from '../model/book.model';
import {API_CONFIG} from '../../../core/config/api-config';
import {ResetProgressType, ResetProgressTypes} from '../../../shared/constants/reset-progress-type';
import {BookStatusUpdateResponse, PersonalRatingUpdateResponse} from '../model/book.model';
import {QueryClient} from '@tanstack/angular-query';
import {
  patchBooksInCache,
  patchBookFieldsInCache,
} from './legacy-book-cache';
import {shelfQueryKeys} from '../../shelf/data/shelf-query-keys';
import {NewestOnlySender} from './newest-only-sender';

interface EpubProgressUpdate {
  readonly bookId: number;
  readonly cfi: string;
  readonly href: string;
  readonly percentage: number;
  readonly bookFileId?: number;
}

function getResetProgressFields(type: ResetProgressType): Partial<Book> {
  if (type === ResetProgressTypes.KOREADER) {
    return {koreaderProgress: undefined};
  }

  if (type === ResetProgressTypes.KOBO) {
    return {koboProgress: undefined};
  }

  return {
    epubProgress: undefined,
    pdfProgress: undefined,
    cbxProgress: undefined,
    audiobookProgress: undefined,
  };
}

@Service()
export class BookPatchService {
  private readonly http = inject(HttpClient);
  private readonly queryClient = inject(QueryClient);
  private readonly url = `${API_CONFIG.BASE_URL}/api/v1/books`;

  /** By book, not by file: a book's e-book files share the place where the reader opens them. */
  private readonly epubProgressSenders = new Map<number, NewestOnlySender<EpubProgressUpdate>>();
  /** By book, the last one that was saved or is about to be. */
  private readonly newestEpubProgress = new Map<number, EpubProgressUpdate>();
  /** The same of all books: it isn't saved twice in a row. */
  private latestEpubProgress: EpubProgressUpdate | null = null;

  updateBookShelves(bookIds: Set<number | undefined>, shelvesToAssign: Set<number | null | undefined>, shelvesToUnassign: Set<number | null | undefined>): Observable<Book[]> {
    const requestPayload = {
      bookIds: Array.from(bookIds),
      shelvesToAssign: Array.from(shelvesToAssign),
      shelvesToUnassign: Array.from(shelvesToUnassign),
    };
    return this.http.post<Book[]>(`${this.url}/shelves`, requestPayload).pipe(
      tap(updatedBooks => {
        patchBooksInCache(this.queryClient, updatedBooks);
        void this.queryClient.invalidateQueries({queryKey: shelfQueryKeys.all()});
      })
    );
  }

  savePdfProgress(bookId: number, page: number, percentage: number, bookFileId?: number): Observable<void> {
    const body: {
      bookId: number;
      pdfProgress: {
        page: number;
        percentage: number;
      };
      fileProgress?: {
        bookFileId: number;
        positionData: string;
        progressPercent: number;
      };
    } = {
      bookId,
      pdfProgress: {
        page,
        percentage
      }
    };
    if (bookFileId) {
      body.fileProgress = {
        bookFileId,
        positionData: String(page),
        progressPercent: percentage
      };
    }
    return this.http.post<void>(`${this.url}/progress`, body).pipe(
      tap(() => {
        patchBookFieldsInCache(this.queryClient, [{
          bookId,
          fields: {pdfProgress: {page, percentage}}
        }]);
      })
    );
  }

  saveEpubProgress(bookId: number, cfi: string, href: string, percentage: number, bookFileId?: number): void {
    const latest = this.latestEpubProgress;
    if (latest?.bookId === bookId && latest.cfi === cfi && latest.href === href && latest.percentage === percentage
      && latest.bookFileId === bookFileId) {
      return;
    }
    const update: EpubProgressUpdate = {bookId, cfi, href, percentage, bookFileId};
    this.latestEpubProgress = update;
    this.newestEpubProgress.set(bookId, update);
    this.epubProgressSender(bookId).next(update);
  }

  /**
   * Saves a place once more that can be the last one saved here: someone can have read elsewhere since. It isn't tried again.
   *
   * @returns settles once the server has it, or that failed
   */
  saveEpubProgressAgain(bookId: number, cfi: string, href: string, percentage: number, bookFileId?: number): Promise<void> {
    this.forgetEpubProgress([bookId]);
    return lastValueFrom(this.postEpubProgress({bookId, cfi, href, percentage, bookFileId}));
  }

  /**
   * Loads a book for the reader. If the last page read here isn't saved yet, the book has that one, whatever the server knows, and
   * it is saved without waiting any longer.
   */
  async loadAtLastPage(bookId: number, load: () => Promise<Book>): Promise<Book> {
    const sender = this.epubProgressSenders.get(bookId);
    sender?.tryAgainNow();
    const unsaved = sender?.unsent;
    const book = await load();
    // It can have been given up or reset while the book was loading.
    return unsaved && unsaved === this.newestEpubProgress.get(bookId)
      ? {...book, epubProgress: {cfi: unsaved.cfi, percentage: unsaved.percentage}} : book;
  }

  /** Before a book's progress is reset, or when it was undone: a page that isn't saved yet would bring it back. The same page can be saved again then. */
  forgetEpubProgress(bookIds: readonly number[]): void {
    bookIds.forEach(id => {
      this.epubProgressSenders.get(id)?.drop();
      this.newestEpubProgress.delete(id);
    });
    if (this.latestEpubProgress && bookIds.includes(this.latestEpubProgress.bookId)) {
      this.latestEpubProgress = null;
    }
  }

  private epubProgressSender(bookId: number): NewestOnlySender<EpubProgressUpdate> {
    let sender = this.epubProgressSenders.get(bookId);
    if (!sender) {
      sender = new NewestOnlySender(update => this.postEpubProgress(update), (update, error) => {
        console.error('Failed to save the reading progress', error);
        if (this.newestEpubProgress.get(bookId) === update) {
          this.newestEpubProgress.delete(bookId);
        }
        if (this.latestEpubProgress === update) {
          this.latestEpubProgress = null;
        }
      });
      this.epubProgressSenders.set(bookId, sender);
    }
    return sender;
  }

  private postEpubProgress({bookId, cfi, href, percentage, bookFileId}: EpubProgressUpdate): Observable<void> {
    const body: {
      bookId: number;
      epubProgress: {
        cfi: string;
        href: string;
        percentage: number;
      };
      fileProgress?: {
        bookFileId: number;
        positionData: string;
        positionHref: string;
        progressPercent: number;
      };
    } = {
      bookId,
      epubProgress: {
        cfi,
        href,
        percentage
      }
    };
    if (bookFileId) {
      body.fileProgress = {
        bookFileId,
        positionData: cfi,
        positionHref: href,
        progressPercent: percentage
      };
    }
    return this.http.post<void>(`${this.url}/progress`, body).pipe(
      tap(() => {
        patchBookFieldsInCache(this.queryClient, [{
          bookId,
          fields: {epubProgress: {cfi, percentage}}
        }]);
      })
    );
  }

  saveCbxProgress(bookId: number, page: number, percentage: number, bookFileId?: number): Observable<void> {
    const body: {
      bookId: number;
      cbxProgress: {
        page: number;
        percentage: number;
      };
      fileProgress?: {
        bookFileId: number;
        positionData: string;
        progressPercent: number;
      };
    } = {
      bookId,
      cbxProgress: {
        page,
        percentage
      }
    };
    if (bookFileId) {
      body.fileProgress = {
        bookFileId,
        positionData: String(page),
        progressPercent: percentage
      };
    }
    return this.http.post<void>(`${this.url}/progress`, body).pipe(
      tap(() => {
        patchBookFieldsInCache(this.queryClient, [{
          bookId,
          fields: {cbxProgress: {page, percentage}}
        }]);
      })
    );
  }

  saveFileProgress(bookId: number, fileProgress: BookFileProgress): Observable<void> {
    return this.http.post<void>(`${this.url}/progress`, {
      bookId,
      fileProgress
    });
  }

  updateDateFinished(bookId: number, dateFinished: string | null): Observable<void> {
    return this.http.post<void>(`${this.url}/progress`, {
      bookId,
      dateFinished
    }).pipe(
      tap(() => {
        patchBookFieldsInCache(this.queryClient, [{bookId, fields: {dateFinished: dateFinished || undefined}}]);
      })
    );
  }

  resetProgress(bookIds: number | number[], type: ResetProgressType): Observable<BookStatusUpdateResponse[]> {
    const ids = Array.isArray(bookIds) ? bookIds : [bookIds];
    const params = new HttpParams().set('type', type);
    if (type === ResetProgressTypes.GRIMMORY) {
      this.forgetEpubProgress(ids);
    }

    return this.http.post<BookStatusUpdateResponse[]>(`${this.url}/reset-progress`, ids, {params}).pipe(
      tap(responses => {
        patchBookFieldsInCache(this.queryClient, responses.map(r => ({
          bookId: r.bookId,
          fields: {
            ...getResetProgressFields(type),
            ...(type === ResetProgressTypes.GRIMMORY
              ? {
                  readStatus: r.readStatus,
                  readStatusModifiedTime: r.readStatusModifiedTime,
                  dateFinished: r.dateFinished,
                  lastReadTime: undefined,
                }
              : {}),
          }
        })));
      })
    );
  }

  updateBookReadStatus(bookIds: number | number[], status: ReadStatus): Observable<BookStatusUpdateResponse[]> {
    const ids = Array.isArray(bookIds) ? bookIds : [bookIds];

    return this.http.post<BookStatusUpdateResponse[]>(`${this.url}/status`, {
      bookIds: ids,
      status
    }).pipe(
      tap(responses => {
        patchBookFieldsInCache(this.queryClient, responses.map(r => ({
          bookId: r.bookId,
          fields: {readStatus: r.readStatus, readStatusModifiedTime: r.readStatusModifiedTime, dateFinished: r.dateFinished}
        })));
      })
    );
  }

  resetPersonalRating(bookIds: number | number[]): Observable<PersonalRatingUpdateResponse[]> {
    const ids = Array.isArray(bookIds) ? bookIds : [bookIds];

    return this.http.post<PersonalRatingUpdateResponse[]>(`${this.url}/reset-personal-rating`, ids).pipe(
      tap(responses => {
        patchBookFieldsInCache(this.queryClient, responses.map(r => ({
          bookId: r.bookId,
          fields: {personalRating: r.personalRating}
        })));
      })
    );
  }

  updatePersonalRating(bookIds: number | number[], rating: number): Observable<PersonalRatingUpdateResponse[]> {
    const ids = Array.isArray(bookIds) ? bookIds : [bookIds];

    return this.http.put<PersonalRatingUpdateResponse[]>(`${this.url}/personal-rating`, {ids, rating}).pipe(
      tap(responses => {
        patchBookFieldsInCache(this.queryClient, responses.map(r => ({
          bookId: r.bookId,
          fields: {personalRating: r.personalRating}
        })));
      })
    );
  }
}
