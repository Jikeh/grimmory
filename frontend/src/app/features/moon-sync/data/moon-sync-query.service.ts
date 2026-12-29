import {HttpClient} from '@angular/common/http';
import {effect, inject, Service} from '@angular/core';
import {infiniteQueryOptions, type QueryFunctionContext, queryOptions, QueryClient} from '@tanstack/angular-query';

import {API_CONFIG} from '../../../core/config/api-config';
import {httpGet, QUERY_DEFAULTS, toAbortablePromise} from '../../../core/data/query-transport';
import {AuthService} from '../../../shared/service/auth.service';
import {UserService} from '../../settings/user-management/user.service';
import {moonSyncQueryKeys} from './moon-sync-query-keys';
import type {
  MoonBookLink, MoonDeletedHighlights, MoonInspection, MoonLinkOverview, MoonReaderFile, MoonReaderSync, MoonSyncAllRun, MoonSyncChoices, MoonSyncHistoryPage, MoonSyncSettingsResponse,
  MoonSyncWarnings,
} from './moon-sync.models';

@Service()
export class MoonSyncQueryService {
  private readonly http = inject(HttpClient);
  private readonly authService = inject(AuthService);
  private readonly queryClient = inject(QueryClient);
  private readonly userService = inject(UserService);
  private readonly url = `${API_CONFIG.BASE_URL}/api/v1/moon-sync`;

  constructor() {
    effect(() => {
      if (this.authService.token() === null) {
        this.queryClient.removeQueries({queryKey: moonSyncQueryKeys.all()});
      }
    });
  }

  settings() {
    return queryOptions({
      queryKey: moonSyncQueryKeys.settings(),
      queryFn: ({signal}) => httpGet<MoonSyncSettingsResponse>(this.http, `${this.url}/settings`, signal),
      ...QUERY_DEFAULTS,
    });
  }

  /** The users Moon+ can be linked to. */
  users() {
    return queryOptions({
      queryKey: moonSyncQueryKeys.users(),
      queryFn: ({signal}) => toAbortablePromise(this.userService.getUsers(), signal),
      ...QUERY_DEFAULTS,
    });
  }

  overview() {
    return queryOptions({
      queryKey: moonSyncQueryKeys.overview(),
      queryFn: ({signal}) => httpGet<MoonLinkOverview>(this.http, `${this.url}/links`, signal),
      ...QUERY_DEFAULTS,
      refetchInterval: query => query.state.data?.linking ? 1000 : false,
    });
  }

  /**
   * What is wrong with sync right now; nothing for users it isn't linked to. Every book's card asks for it, and the server says
   * when it changes, so it is seldom read again without that.
   */
  warnings() {
    return queryOptions({
      queryKey: moonSyncQueryKeys.warnings(),
      queryFn: ({signal}) => httpGet<MoonSyncWarnings>(this.http, `${this.url}/warnings`, signal),
      ...QUERY_DEFAULTS,
      staleTime: 5 * 60_000,
    });
  }

  /** How far syncing every linked book is. The background sync can start it at any time. */
  syncAll() {
    return queryOptions({
      queryKey: moonSyncQueryKeys.syncAll(),
      queryFn: ({signal}) => httpGet<MoonSyncAllRun>(this.http, `${this.url}/sync-all`, signal),
      ...QUERY_DEFAULTS,
      refetchInterval: query => query.state.data?.running ? 1000 : 60_000,
    });
  }

  bookLinks(bookId: number) {
    return queryOptions({
      queryKey: moonSyncQueryKeys.bookLinks(bookId),
      queryFn: ({signal}) => httpGet<readonly MoonBookLink[]>(this.http, `${this.url}/books/${bookId}/links`, signal),
      ...QUERY_DEFAULTS,
    });
  }

  /** Whether the reader is to ask Moon+ for its position. A book waits for this to open, so it is asked once and each time. */
  reader({bookId, bookFileId}: MoonReaderFile) {
    return queryOptions({
      queryKey: moonSyncQueryKeys.reader(bookId, bookFileId),
      queryFn: ({signal}) => httpGet<MoonReaderSync>(this.http, `${this.url}/books/${bookId}/files/${bookFileId}/reader`, signal),
      staleTime: 0,
      retry: false,
    });
  }

  /** What can be decided about a book's sync. */
  choices(bookId: number) {
    return queryOptions({
      queryKey: moonSyncQueryKeys.choices(bookId),
      queryFn: ({signal}) => httpGet<MoonSyncChoices>(this.http, `${this.url}/books/${bookId}/choices`, signal),
      ...QUERY_DEFAULTS,
    });
  }

  /** What sync deleted lately, and can be brought back. */
  deletedHighlights(bookId: number) {
    return queryOptions({
      queryKey: moonSyncQueryKeys.deletedHighlights(bookId),
      queryFn: ({signal}) => httpGet<MoonDeletedHighlights>(this.http, `${this.url}/books/${bookId}/deleted-highlights`, signal),
      ...QUERY_DEFAULTS,
    });
  }

  /** Both sides of a book as they are, for admins. Reads Moon+'s files each time, so only when someone looks or asks again. */
  inspection(bookId: number) {
    return queryOptions({
      queryKey: moonSyncQueryKeys.inspection(bookId),
      queryFn: ({signal}) => httpGet<readonly MoonInspection[]>(this.http, `${this.url}/books/${bookId}/inspection`, signal),
      staleTime: 0,
      gcTime: 0,
      retry: false,
      refetchOnWindowFocus: false,
    });
  }

  /** What sync did, newest first: with one book, or with all, which is only for admins. */
  history(bookId: number | null) {
    const url = bookId === null ? `${this.url}/history` : `${this.url}/books/${bookId}/history`;
    const key = moonSyncQueryKeys.history(bookId);
    return infiniteQueryOptions({
      queryKey: key,
      queryFn: ({pageParam, signal}: QueryFunctionContext<typeof key, number | null>) =>
        httpGet<MoonSyncHistoryPage>(this.http, url, signal, pageParam === null ? {} : {before: pageParam}),
      initialPageParam: null,
      getNextPageParam: page => page.next,
      ...QUERY_DEFAULTS,
    });
  }
}
