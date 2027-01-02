import {inject, Injectable} from '@angular/core';
import {lastValueFrom} from 'rxjs';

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

  initialize(bookId: number, bookFileId?: number): void {
    this.forget();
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

  /** Whether the page that is shown is to be saved when the reader closes. */
  get savesOnClose(): boolean {
    return !this.holdsOpened;
  }

  protected write({page, percentage}: SavedPage): void {
    if (!this.isClosed) {
      this.bookService.savePdfProgress(this.bookId, page, percentage, this.bookFileId).subscribe();
    }
  }

  protected async writeAgain({page, percentage}: SavedPage): Promise<void> {
    await lastValueFrom(this.bookService.savePdfProgress(this.bookId, page, percentage, this.bookFileId));
  }
}
