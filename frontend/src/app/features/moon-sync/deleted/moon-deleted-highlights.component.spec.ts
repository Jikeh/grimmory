import {HttpTestingController} from '@angular/common/http/testing';
import {type ComponentFixture, TestBed} from '@angular/core/testing';
import {QueryClient} from '@tanstack/angular-query';
import {afterEach, beforeEach, describe, expect, it} from 'vitest';

import {API_CONFIG} from '../../../core/config/api-config';
import {createAuthServiceStub, createQueryClientHarness, flushQueryAsync} from '../../../core/testing/query-testing';
import {getTranslocoModule} from '../../../core/testing/transloco-testing';
import {AuthService} from '../../../shared/service/auth.service';
import {readingQueryKeys} from '../../reading/data/reading-query-keys';
import {UserService} from '../../settings/user-management/user.service';
import type {MoonDeletedHighlights, MoonSyncHistoryEntry} from '../data/moon-sync.models';
import {MoonDeletedHighlightsComponent} from './moon-deleted-highlights.component';

const URL = `${API_CONFIG.BASE_URL}/api/v1/moon-sync/books/3`;
const FROM_MOON: MoonDeletedHighlights['highlights'][number] = {
  id: 7, direction: 'TO_GRIMMORY', text: 'I must not fear.', color: '#00AAFF', style: 'highlight', note: 'the litany', chapterTitle: 'Book One',
  deletedAt: '2026-12-24T10:00:00Z', keptUntil: '2027-01-23T10:00:00Z',
};
const FROM_HERE: MoonDeletedHighlights['highlights'][number] = {...FROM_MOON, id: 6, direction: 'TO_MOON', text: 'Fear is the mind-killer.', note: null};
const SENT: MoonSyncHistoryEntry = {
  id: 9, createdAt: '2026-12-25T10:00:00Z', bookId: 3, bookTitle: 'Dune', bookFileId: 30, fileName: 'Dune.epub', direction: 'TO_MOON',
  kind: 'HIGHLIGHTS', result: 'APPLIED', note: null, problem: null, moonFileName: 'Dune.epub', moonPlace: null, grimmoryPercent: null,
  incomingPercent: null, highlights: {added: 1, changed: 0, replaced: 0, deleted: 0, kept: 0, paired: 0, leftOut: 0, examples: []}, dryRun: false,
};

describe('MoonDeletedHighlightsComponent', () => {
  let fixture: ComponentFixture<MoonDeletedHighlightsComponent>;
  let http: HttpTestingController;
  let client: QueryClient;

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [MoonDeletedHighlightsComponent, getTranslocoModule()],
      providers: [
        ...createQueryClientHarness().providers,
        {provide: AuthService, useValue: createAuthServiceStub()},
        {provide: UserService, useValue: {}},
      ],
    });
    http = TestBed.inject(HttpTestingController);
    client = TestBed.inject(QueryClient);
    client.setQueryData(readingQueryKeys.annotations(3), []);
  });

  afterEach(() => {
    http.verify();
    fixture.nativeElement.remove();
    TestBed.resetTestingModule();
  });

  async function show(answer: MoonDeletedHighlights): Promise<void> {
    fixture = TestBed.createComponent(MoonDeletedHighlightsComponent);
    document.body.append(element());
    fixture.componentRef.setInput('bookId', 3);
    await flushQueryAsync(2);
    await answerList(answer);
  }

  async function answerList(answer: MoonDeletedHighlights): Promise<void> {
    http.expectOne(`${URL}/deleted-highlights`).flush(answer);
    await flushQueryAsync(2);
  }

  async function open(): Promise<void> {
    button('Recently deleted by sync')!.click();
    await flushQueryAsync(2);
  }

  const element = () => fixture.nativeElement as HTMLElement;
  const text = () => element().textContent.replace(/\s+/g, ' ').trim();
  const button = (label: string) => [...element().querySelectorAll('button')].find(candidate => candidate.textContent.trim().startsWith(label));
  const items = () => [...element().querySelectorAll('li')].map(item => item.textContent.replace(/\s+/g, ' ').trim());
  const annotationsAreStale = () => client.getQueryState(readingQueryKeys.annotations(3))?.isInvalidated;

  it('shows nothing and takes no room when nothing was deleted', async () => {
    await show({restorable: true, highlights: []});

    expect(text()).toBe('');
    expect(element().classList).toContain('hidden');
  });

  it('lists what was deleted on which side, and until when it is kept', async () => {
    await show({restorable: true, highlights: [FROM_MOON, FROM_HERE]});
    expect(button('Recently deleted by sync (2)')).toBeDefined();
    await open();

    expect(items()).toEqual([
      expect.stringMatching(/^I must not fear\.\s?the litany Deleted in Moon\+, and here on Dec 24, 2026.*\. Kept until Jan 23, 2027\. Restore$/),
      expect.stringMatching(/^Fear is the mind-killer\. Deleted here, and in Moon\+ on Dec 24, 2026.*\. Kept until Jan 23, 2027\. Restore$/),
    ]);
  });

  it('restores one, and says what Moon+ got', async () => {
    await show({restorable: true, highlights: [FROM_MOON]});
    await open();

    button('Restore')!.click();
    await flushQueryAsync(2);
    http.expectOne({method: 'POST', url: `${URL}/deleted-highlights/7/restore`}).flush([SENT]);
    await flushQueryAsync(2);
    await answerList({restorable: true, highlights: []});

    expect(text()).toBe('Highlights sent to Moon+: 1 new.');
    expect(annotationsAreStale()).toBe(true);
  });

  it('says so when it only came back here', async () => {
    await show({restorable: true, highlights: [FROM_MOON]});
    await open();

    button('Restore')!.click();
    await flushQueryAsync(2);
    http.expectOne(`${URL}/deleted-highlights/7/restore`).flush([]);
    await flushQueryAsync(2);
    await answerList({restorable: true, highlights: []});

    expect(text()).toBe('The highlight is back in Grimmory.');
    expect(annotationsAreStale()).toBe(true);
  });

  it('looks again when one can\'t be restored any more', async () => {
    await show({restorable: true, highlights: [FROM_MOON]});
    await open();

    button('Restore')!.click();
    await flushQueryAsync(2);
    http.expectOne(`${URL}/deleted-highlights/7/restore`).flush({status: 404, message: 'gone'}, {status: 404, statusText: 'Not Found'});
    await flushQueryAsync(2);
    await answerList({restorable: true, highlights: []});

    expect(text()).toBe('');
    expect(annotationsAreStale()).toBe(false);
  });

  it('restores nothing in a dry run', async () => {
    await show({restorable: false, highlights: [FROM_MOON]});
    await open();

    expect(text()).toContain('This is a dry run');
    expect(button('Restore')!.disabled).toBe(true);
  });
});
