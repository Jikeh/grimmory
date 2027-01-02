import {inject, Injectable} from '@angular/core';
import {lastValueFrom, type Observable, tap} from 'rxjs';

import {BookService} from '../../../book/service/book.service';
import {PageSaving} from '../../../moon-sync/reader/page-saving';

interface SavedPage {
  readonly page: number;
  readonly percentage: number;
}

/** Saves the page of a PDF that is shown, unless that is held back. */
@Injectable()
export class PdfProgressService extends PageSaving<SavedPage> {
  private readonly bookService = inject(BookService);

  private bookId!: number;
  private bookFileId?: number;
  private isClosed = false;
  /** The last page that the server has from this reader. */
  private lastSaved: number | null = null;

  initialize(bookId: number, bookFileId?: number): void {
    this.forget();
    this.lastSaved = null;
    this.bookId = bookId;
    this.bookFileId = bookFileId;
  }

  savePage(page: number, percentage: number): void {
    this.save({page, percentage});
  }

  /** The reader has saved its last page itself: one still held back would only be written over what was read since. */
  close(): void {
    this.isClosed = true;
  }

  /** Whether a page that is shown is to be saved when the reader closes: not once more, as Grimmory can be elsewhere since, after an undo for example. */
  savesOnClose(page: number): boolean {
    return !this.holdsOpened && page !== this.lastSaved;
  }

  protected write(page: SavedPage): void {
    if (!this.isClosed) {
      this.post(page).subscribe();
    }
  }

  protected writeAgain(page: SavedPage): Promise<void> {
    return lastValueFrom(this.post(page));
  }

  private post({page, percentage}: SavedPage): Observable<void> {
    return this.bookService.savePdfProgress(this.bookId, page, percentage, this.bookFileId).pipe(tap(() => this.lastSaved = page));
  }
}
