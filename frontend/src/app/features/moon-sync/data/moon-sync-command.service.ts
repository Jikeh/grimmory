import {HttpClient, HttpErrorResponse} from '@angular/common/http';
import {inject, Service} from '@angular/core';
import {TranslocoService} from '@jsverse/transloco';
import {mutationOptions, type QueryClient} from '@tanstack/angular-query';
import {lastValueFrom} from 'rxjs';

import {API_CONFIG} from '../../../core/config/api-config';
import {reconcileBookCacheChangeSet} from '../../book/service/legacy-book-cache';
import {readingQueryKeys} from '../../reading/data/reading-query-keys';
import {invalidateMoonSyncResults} from './invalidate-moon-sync-results';
import {moonSyncCommandKeys, moonSyncCommandScopes} from './moon-sync-command-keys';
import {moonSyncQueryKeys} from './moon-sync-query-keys';
import type {
  MoonBookLink, MoonBookSync, MoonConnection, MoonConnectionTestResult, MoonHighlightRestoration, MoonReaderFile, MoonReaderOpening, MoonReaderPlace, MoonSettingsToSave, MoonSyncAllRun, MoonSyncDecision,
  MoonSyncHistoryEntry, MoonSyncSettingsResponse, PlaceAfterUndo,
} from './moon-sync.models';

/** Whether a sync made, changed or deleted highlights in Grimmory. */
export function changesHighlights(entries: readonly MoonSyncHistoryEntry[]): boolean {
  return entries.some(entry => entry.kind === 'HIGHLIGHTS' && entry.direction === 'TO_GRIMMORY' && entry.result === 'APPLIED' && !entry.dryRun);
}

@Service()
export class MoonSyncCommandService {
  private readonly http = inject(HttpClient);
  private readonly t = inject(TranslocoService);
  private readonly url = `${API_CONFIG.BASE_URL}/api/v1/moon-sync`;

  /**
   * Saves every setting at once. They are shown as saved right away, so a second switch flipped before the first is
   * stored builds on it, and the saves run one after another. The answer says when nothing was saved, because someone has to confirm it.
   */
  saveSettings() {
    return mutationOptions({
      mutationKey: moonSyncCommandKeys.saveSettings(),
      scope: moonSyncCommandScopes.settings,
      // Without a network it fails, rather than wait for one with switches that look saved.
      networkMode: 'always',
      mutationFn: ({settings, askBeforeSending}: MoonSettingsToSave) =>
        lastValueFrom(this.http.put<MoonSyncSettingsResponse>(`${this.url}/settings`, settings, {params: {askBeforeSending}})),
      onMutate: async ({settings}, {client}) => {
        await client.cancelQueries({queryKey: moonSyncQueryKeys.settings()});
        client.setQueryData<MoonSyncSettingsResponse>(moonSyncQueryKeys.settings(),
          response => response && {...response, settings});
      },
      onSettled: async (response, error, _variables, _onMutateResult, {client}) => {
        if (client.isMutating({mutationKey: moonSyncCommandKeys.saveSettings()}) > 1) {
          // What is stored now lacks the saves still waiting; the last one reads it.
          return;
        }
        if (response && response.booksToConfirm !== null) {
          client.setQueryData(moonSyncQueryKeys.settings(), response);
          // The question doesn't wait for it. An earlier save may have gone through.
          void this.refreshAfterSaving(client, false);
          return;
        }
        await this.refreshAfterSaving(client, error !== null);
      },
    });
  }

  private async refreshAfterSaving(client: QueryClient, failed: boolean): Promise<void> {
    await client.invalidateQueries({queryKey: moonSyncQueryKeys.settings()});
    if (failed && client.getQueryState(moonSyncQueryKeys.settings())?.isInvalidated) {
      // What is stored couldn't be read either. Rather show nothing than switches that look saved.
      await client.resetQueries({queryKey: moonSyncQueryKeys.settings()});
    }
    await client.invalidateQueries({queryKey: moonSyncQueryKeys.links()});
    // Both are the linked user's.
    await invalidateMoonSyncResults(client);
    // Turning sync on starts it.
    await client.invalidateQueries({queryKey: moonSyncQueryKeys.syncAll()});
  }

  testConnection() {
    return mutationOptions({
      mutationKey: moonSyncCommandKeys.testConnection(),
      mutationFn: (connection: MoonConnection) =>
        lastValueFrom(this.http.post<MoonConnectionTestResult>(`${this.url}/connection-test`, connection)),
    });
  }

  /** Links Moon+'s new books and syncs every linked one, which goes on in the background. */
  syncAll() {
    return mutationOptions({
      mutationKey: moonSyncCommandKeys.syncAll(),
      mutationFn: () => lastValueFrom(this.http.post<MoonSyncAllRun>(`${this.url}/sync-all`, null)),
      onSuccess: (run, _variables, _onMutateResult, {client}) => {
        client.setQueryData(moonSyncQueryKeys.syncAll(), run);
      },
    });
  }

  /**
   * Takes over what is new in Moon+ for a book, or else sends Grimmory's position there. Highlights go both ways, also with
   * `pullOnly`. The answer says what was done or decided; it is empty for nothing new.
   */
  syncBook() {
    return mutationOptions({
      mutationKey: moonSyncCommandKeys.syncBook(),
      mutationFn: ({bookId, pullOnly}: MoonBookSync) =>
        lastValueFrom(this.http.post<readonly MoonSyncHistoryEntry[]>(`${this.url}/books/${bookId}/${pullOnly ? 'pull' : 'sync'}`, null)),
      onSuccess: (entries, {bookId}, _onMutateResult, {client}) => this.refresh(client, bookId, entries),
    });
  }

  /**
   * Chooses a side after Moon+'s position was left alone, or undoes the last sync. The answer says what was done; it is
   * empty when that couldn't be decided any more.
   */
  decide() {
    return mutationOptions({
      mutationKey: moonSyncCommandKeys.decide(),
      mutationFn: ({bookId, entryId, choice}: MoonSyncDecision) =>
        lastValueFrom(this.http.post<readonly MoonSyncHistoryEntry[]>(`${this.url}/books/${bookId}/history/${entryId}/${choice}`, null)),
      onSuccess: (entries, {bookId}, _onMutateResult, {client}) => this.refresh(client, bookId, entries),
    });
  }

  /**
   * Brings back a highlight that sync deleted, and syncs the book's highlights. The answer says what that did, which can be nothing. Fails when
   * there is another highlight at its place by now, or it is too late.
   */
  restoreHighlight() {
    return mutationOptions({
      mutationKey: moonSyncCommandKeys.restoreHighlight(),
      mutationFn: ({bookId, id}: MoonHighlightRestoration) =>
        lastValueFrom(this.http.post<readonly MoonSyncHistoryEntry[]>(`${this.url}/books/${bookId}/deleted-highlights/${id}/restore`, null)),
      onSuccess: (entries, {bookId}, _onMutateResult, {client}) => {
        this.refreshHighlights(client, bookId);
        return this.refresh(client, bookId, entries);
      },
      onError: (_error, {bookId}, _onMutateResult, {client}) => client.invalidateQueries({queryKey: moonSyncQueryKeys.deletedHighlights(bookId)}),
    });
  }

  /**
   * Looks for Moon+'s position before the reader opens a file, or when someone is back at one that is open. The answer is null
   * when it can go on at its own place. When it fails, too, so nobody is told.
   */
  openReader() {
    return mutationOptions({
      mutationKey: moonSyncCommandKeys.openReader(),
      mutationFn: ({opening, stayedOpen, ...file}: MoonReaderFile & {readonly opening: MoonReaderOpening; readonly stayedOpen: boolean}) =>
        lastValueFrom(this.http.post<MoonReaderPlace | PlaceAfterUndo | null>(`${this.readerUrl(file)}/open`, {...opening, stayedOpen})),
      // A device that was asleep has no connection at first.
      retry: (failures, error) => failures < 3 && error instanceof HttpErrorResponse && error.status === 0,
      // The reader waits for the answer, but not for this.
      onSuccess: (place, {bookId}, _onMutateResult, {client}) => {
        void invalidateMoonSyncResults(client);
        this.refreshChangedLinks(client, bookId, []);
        if (place && !place.ask) {
          void this.refetchBook(client, bookId);
        }
      },
      meta: {errorToast: false},
    });
  }

  /** Syncs the highlights of a file that the reader opens, both ways. The server says itself when that fails. */
  syncHighlights() {
    return mutationOptions({
      mutationKey: moonSyncCommandKeys.syncHighlights(),
      mutationFn: (file: MoonReaderFile) =>
        lastValueFrom(this.http.post<readonly MoonSyncHistoryEntry[]>(`${this.readerUrl(file)}/highlights`, null)),
      onSuccess: (entries, {bookId}, _onMutateResult, {client}) => void this.refresh(client, bookId, entries),
      meta: {errorToast: false},
    });
  }

  /** Takes over the position of Moon+'s that the reader asked about. */
  jump() {
    return mutationOptions({
      mutationKey: moonSyncCommandKeys.jump(),
      mutationFn: ({moonPlace, ...file}: MoonReaderFile & {readonly moonPlace: string}) =>
        lastValueFrom(this.http.post<readonly MoonSyncHistoryEntry[]>(`${this.readerUrl(file)}/jump`, null, {params: {moonPlace}})),
      onSuccess: (entries, {bookId}, _onMutateResult, {client}) => void this.refresh(client, bookId, entries),
    });
  }

  /**
   * Keeps Grimmory's position instead of the one of Moon+'s that the reader asked about, or goes back to it if that was taken
   * over meanwhile. Fails, too, when Moon+ couldn't be told.
   */
  stay() {
    return mutationOptions({
      mutationKey: moonSyncCommandKeys.stay(),
      mutationFn: async ({moonPlace, ...file}: MoonReaderFile & {readonly moonPlace: string}) => {
        const entries = await lastValueFrom(
          this.http.post<readonly MoonSyncHistoryEntry[]>(`${this.readerUrl(file)}/stay`, null, {params: {moonPlace}}));
        if (entries.some(({result}) => result === 'FAILED' || result === 'UNREADABLE')) {
          throw new Error(this.t.translate('moonSync.sync.error'));
        }
      },
      onSettled: (_data, _error, {bookId}, _onMutateResult, {client}) => {
        void invalidateMoonSyncResults(client);
        void this.refetchBook(client, bookId);
      },
    });
  }

  private readerUrl({bookId, bookFileId}: MoonReaderFile): string {
    return `${this.url}/books/${bookId}/files/${bookFileId}/reader`;
  }

  private async refresh(client: QueryClient, bookId: number, entries: readonly MoonSyncHistoryEntry[]): Promise<void> {
    // A sync can settle a choice or a warning without having anything to say.
    await Promise.all([
      client.invalidateQueries({queryKey: entries.length ? moonSyncQueryKeys.histories() : moonSyncQueryKeys.choices(bookId)}),
      client.invalidateQueries({queryKey: moonSyncQueryKeys.warnings()}),
    ]);
    if (entries.some(entry => entry.direction === 'TO_MOON' && entry.result === 'APPLIED' && !entry.dryRun)) {
      // Moon+ can have had no file of the book until now.
      void client.invalidateQueries({queryKey: moonSyncQueryKeys.bookLinks(bookId)});
    } else {
      this.refreshChangedLinks(client, bookId, entries);
    }
    if (changesHighlights(entries)) {
      this.refreshHighlights(client, bookId);
    }
    if (entries.some(entry => entry.kind === 'PROGRESS' && entry.direction === 'TO_GRIMMORY' && (entry.result === 'APPLIED' || entry.result === 'UNDONE') && !entry.dryRun)) {
      await this.refetchBook(client, bookId);
    }
  }

  private refreshHighlights(client: QueryClient, bookId: number): void {
    void client.invalidateQueries({queryKey: readingQueryKeys.annotations(bookId)});
    void client.invalidateQueries({queryKey: readingQueryKeys.notebook()});
  }

  /** A sync looks for files of Moon+'s that belong to the book, and can link one without having anything to say. */
  private refreshChangedLinks(client: QueryClient, bookId: number, entries: readonly MoonSyncHistoryEntry[]): void {
    const links = client.getQueryData<readonly MoonBookLink[]>(moonSyncQueryKeys.bookLinks(bookId)) ?? [];
    const couldBeLinked = links.some(link => link.synced && link.state === 'NOT_LINKED');
    const isLinkedElsewhere = links.length > 0 && entries.some(entry => !links.some(link => link.moonFileName === entry.moonFileName));
    if (couldBeLinked || isLinkedElsewhere) {
      void client.invalidateQueries({queryKey: moonSyncQueryKeys.bookLinks(bookId)});
    }
  }

  private refetchBook(client: QueryClient, bookId: number): Promise<void> {
    return reconcileBookCacheChangeSet(client, {changedBookIds: [bookId]}, {legacyList: 'needs-refetch'});
  }
}
