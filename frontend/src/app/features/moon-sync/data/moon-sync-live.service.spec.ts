import {TestBed} from '@angular/core/testing';
import {TranslocoService} from '@jsverse/transloco';
import {MessageService} from '@openng/optimus-ui/api';
import {QueryClient} from '@tanstack/angular-query';
import {firstValueFrom, Subject} from 'rxjs';
import {beforeEach, describe, expect, it, vi} from 'vitest';

import {createQueryClientHarness} from '../../../core/testing/query-testing';
import {getTranslocoModule} from '../../../core/testing/transloco-testing';
import {RxStompService} from '../../../shared/websocket/rx-stomp.service';
import {MoonSyncLiveService} from './moon-sync-live.service';
import {moonSyncQueryKeys} from './moon-sync-query-keys';
import type {MoonSyncFailure} from './moon-sync.models';

const FAILURE: MoonSyncFailure = {
  book: 'Dune', kind: 'PROGRESS', direction: 'TO_MOON', result: 'FAILED', problem: 'UNREACHABLE', moonFileName: 'Dune_12.epub',
};

describe('MoonSyncLiveService', () => {
  const add = vi.fn();
  let topics: Record<string, Subject<{body: string}>>;
  let client: QueryClient;
  let live: MoonSyncLiveService;

  beforeEach(async () => {
    add.mockReset();
    topics = {};
    TestBed.configureTestingModule({
      imports: [getTranslocoModule()],
      providers: [
        ...createQueryClientHarness().providers,
        {provide: RxStompService, useValue: {watch: (topic: string) => topics[topic] = new Subject()}},
        {provide: MessageService, useValue: {add}},
      ],
    });
    await firstValueFrom(TestBed.inject(TranslocoService).load('en'));
    client = TestBed.inject(QueryClient);
    live = TestBed.inject(MoonSyncLiveService);
    live.listen();
  });

  it('reads the warnings again when they changed, and what can be chosen about a book', () => {
    client.setQueryData(moonSyncQueryKeys.warnings(), {general: [], books: []});
    client.setQueryData(moonSyncQueryKeys.choices(3), {skipped: [], undoable: []});

    topics['/user/queue/moon-sync-warnings'].next({body: '{}'});

    expect(client.getQueryState(moonSyncQueryKeys.warnings())?.isInvalidated).toBe(true);
    expect(client.getQueryState(moonSyncQueryKeys.choices(3))?.isInvalidated).toBe(true);
    expect(add).not.toHaveBeenCalled();
  });

  it.each([
    [FAILURE, 'Couldn\'t send Grimmory\'s position to Moon+. The server can\'t reach Google Drive. Check its internet connection.'],
    [{...FAILURE, direction: 'TO_GRIMMORY', problem: null}, 'Something went wrong in Grimmory. The server\'s log has the details.'],
    [{...FAILURE, direction: 'TO_GRIMMORY', result: 'UNREADABLE', problem: null}, 'Moon+\'s position file Dune_12.epub.po holds no position in an e-book.'],
    [{...FAILURE, kind: 'HIGHLIGHTS', direction: 'TO_GRIMMORY', problem: null}, 'Couldn\'t bring Moon+\'s highlights to Grimmory. The server\'s log has the details.'],
  ] as const)('says at once that a sync failed', (failure, detail) => {
    topics['/user/queue/moon-sync-failed'].next({body: JSON.stringify(failure)});

    expect(add).toHaveBeenCalledExactlyOnceWith({severity: 'error', summary: 'Couldn\'t sync Dune with Moon+', detail});
  });

  it('listens once', () => {
    const before = {...topics};

    live.listen();

    expect(topics).toEqual(before);
  });
});
