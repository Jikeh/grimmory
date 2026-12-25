import {HttpClient} from '@angular/common/http';
import {inject, Service} from '@angular/core';
import {mutationOptions, type QueryClient} from '@tanstack/angular-query';
import {lastValueFrom} from 'rxjs';

import {API_CONFIG} from '../../../core/config/api-config';
import {reconcileBookCacheChangeSet} from '../../book/service/legacy-book-cache';
import {moonSyncCommandKeys, moonSyncCommandScopes} from './moon-sync-command-keys';
import {moonSyncQueryKeys} from './moon-sync-query-keys';
import type {
  MoonBookSync, MoonConnection, MoonConnectionTestResult, MoonSyncDecision, MoonSyncHistoryEntry, MoonSyncSettings, MoonSyncSettingsResponse,
} from './moon-sync.models';

@Service()
export class MoonSyncCommandService {
  private readonly http = inject(HttpClient);
  private readonly url = `${API_CONFIG.BASE_URL}/api/v1/moon-sync`;

  /**
   * Saves every setting at once. They are shown as saved right away, so a second switch flipped before the first is
   * stored builds on it, and the saves run one after another.
   */
  saveSettings() {
    return mutationOptions({
      mutationKey: moonSyncCommandKeys.saveSettings(),
      scope: moonSyncCommandScopes.settings,
      mutationFn: (settings: MoonSyncSettings) =>
        lastValueFrom(this.http.put<MoonSyncSettingsResponse>(`${this.url}/settings`, settings)),
      onMutate: async (settings, {client}) => {
        await client.cancelQueries({queryKey: moonSyncQueryKeys.settings()});
        client.setQueryData<MoonSyncSettingsResponse>(moonSyncQueryKeys.settings(),
          response => response && {...response, settings});
      },
      onSettled: async (_data, _error, _settings, _onMutateResult, {client}) => {
        if (client.isMutating({mutationKey: moonSyncCommandKeys.saveSettings()}) > 1) {
          // What is stored now lacks the saves still waiting; the last one reads it.
          return;
        }
        await client.invalidateQueries({queryKey: moonSyncQueryKeys.settings()});
        await client.invalidateQueries({queryKey: moonSyncQueryKeys.links()});
        // It is the linked user's.
        await client.invalidateQueries({queryKey: moonSyncQueryKeys.histories()});
      },
    });
  }

  testConnection() {
    return mutationOptions({
      mutationKey: moonSyncCommandKeys.testConnection(),
      mutationFn: (connection: MoonConnection) =>
        lastValueFrom(this.http.post<MoonConnectionTestResult>(`${this.url}/connection-test`, connection)),
    });
  }

  /**
   * Takes over what is new in Moon+ for a book, or else sends Grimmory's position there. The answer says what was done or
   * decided; it is empty for nothing new.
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

  private async refresh(client: QueryClient, bookId: number, entries: readonly MoonSyncHistoryEntry[]): Promise<void> {
    // A sync can settle a choice without having anything to say.
    await client.invalidateQueries({queryKey: entries.length ? moonSyncQueryKeys.histories() : moonSyncQueryKeys.choices(bookId)});
    if (entries.some(entry => entry.direction === 'TO_GRIMMORY' && (entry.result === 'APPLIED' || entry.result === 'UNDONE') && !entry.dryRun)) {
      await reconcileBookCacheChangeSet(client, {changedBookIds: [bookId]}, {legacyList: 'needs-refetch'});
    }
  }
}
