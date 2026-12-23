import {HttpClient} from '@angular/common/http';
import {inject, Service} from '@angular/core';
import {mutationOptions} from '@tanstack/angular-query';
import {lastValueFrom} from 'rxjs';

import {API_CONFIG} from '../../../core/config/api-config';
import {moonSyncCommandKeys, moonSyncCommandScopes} from './moon-sync-command-keys';
import {moonSyncQueryKeys} from './moon-sync-query-keys';
import type {MoonConnection, MoonConnectionTestResult, MoonSyncSettings, MoonSyncSettingsResponse} from './moon-sync.models';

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
}
