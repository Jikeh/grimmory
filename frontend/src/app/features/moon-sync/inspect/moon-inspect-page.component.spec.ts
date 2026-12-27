import {HttpTestingController} from '@angular/common/http/testing';
import {TestBed} from '@angular/core/testing';
import {provideRouter} from '@angular/router';
import {RouterTestingHarness} from '@angular/router/testing';
import {QueryClient} from '@tanstack/angular-query';
import {afterEach, beforeEach, describe, expect, it} from 'vitest';

import {API_CONFIG} from '../../../core/config/api-config';
import {createAuthServiceStub, createQueryClientHarness, flushQueryAsync} from '../../../core/testing/query-testing';
import {getTranslocoModule} from '../../../core/testing/transloco-testing';
import {AuthService} from '../../../shared/service/auth.service';
import {BookService} from '../../book/service/book.service';
import {UserService} from '../../settings/user-management/user.service';
import {moonSyncQueryKeys} from '../data/moon-sync-query-keys';
import type {MoonInspection, MoonPlaceTrace} from '../data/moon-sync.models';
import {MoonInspectPageComponent} from './moon-inspect-page.component';

const URL = `${API_CONFIG.BASE_URL}/api/v1/moon-sync/books/3/inspection`;
const STEPS: MoonPlaceTrace = {
  chapter: {title: 'XII', files: [{index: 14, href: 'OEBPS/xii.xhtml', htmlFrom: 310}], chunks: 4},
  chunk: {
    htmlStart: 0, htmlEnd: 100_120, renderedLength: 91_000, inexactFrom: null, inexactReason: null, plainOffset: 24_990,
    text: {before: 'says the ', after: 'citizen, to the point'},
  },
  section: {index: 14, href: 'OEBPS/xii.xhtml', offset: 25_013, exact: true, text: {before: 'he says the ', after: 'citizen, in the file'}},
  place: {cfi: 'epubcfi(/6/30!/4/88/1:12)', href: 'OEBPS/xii.xhtml', exact: true},
  failure: null, detail: null,
};
const INSPECTION: MoonInspection = {
  bookFileId: 30, fileName: 'Ulysses.epub', type: 'EPUB', moonFileName: 'Ulysses_2.epub', problem: null,
  positionFile: {name: 'Ulysses_2.epub.po', modifiedAt: '2026-12-26T10:00:00Z', md5: 'abc123', text: '17386*15@0#24956:33.8%', error: null},
  notesFile: {name: 'Ulysses_2.epub.an', modifiedAt: '2026-12-25T10:00:00Z', md5: 'def456', text: '1000\nindent:true\ntrim:true', error: null},
  position: {deviceId: '17386', chapter: 15, split: 0, offset: 24_956, page: null, percent: '33.8', webViewScrollOffset: null, sentByGrimmory: false},
  renderMode: {trimBlankSpace: true, indentParagraph: false, calibrated: true},
  bookError: null,
  conversion: {steps: STEPS, page: null, percent: 34.1},
  synced: true, dryRun: false, exact: true,
  state: {
    moonModifiedAt: '2026-12-24T10:00:00Z', moonMd5: 'old789', moonPosition: '17386*15@0#0:32.6%', positionUnresolvable: false,
    grimmoryPosition: 'epubcfi(/6/30!/4/2/1:0)', grimmoryPercent: 32.6, inStep: true, overwriteMoon: false, skippedPlace: null,
  },
  opened: null,
  grimmory: {
    file: {position: 'epubcfi(/6/30!/4/90,/1:0,/1:80)', href: null, percent: 35, readAt: '2026-12-26T09:00:00Z'},
    book: {position: 'epubcfi(/6/30!/4/90,/1:0,/1:80)', href: null, percent: 35, readAt: '2026-12-26T09:00:00Z'},
    text: {before: 'where ', after: 'Grimmory is'},
    inMoon: {chapter: 15, split: 0, offset: 26_100, exact: true},
    pageInMoon: null,
  },
};

describe('MoonInspectPageComponent', () => {
  let http: HttpTestingController;
  let harness: RouterTestingHarness;

  beforeEach(() => {
    const queries = createQueryClientHarness();
    TestBed.configureTestingModule({
      imports: [getTranslocoModule()],
      providers: [
        ...queries.providers,
        provideRouter([{path: 'book/:bookId/moon-sync', component: MoonInspectPageComponent}]),
        {provide: AuthService, useValue: createAuthServiceStub()},
        {provide: UserService, useValue: {currentUser: () => null}},
        {provide: BookService, useValue: {
          bookDetailQueryOptions: (id: number) => ({queryKey: ['book', id], queryFn: () => ({metadata: {title: 'Ulysses'}})}),
        }},
      ],
    });
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    http.verify();
    TestBed.resetTestingModule();
  });

  async function show(...inspections: readonly MoonInspection[]): Promise<void> {
    harness = await RouterTestingHarness.create('/book/3/moon-sync');
    await flushQueryAsync(2);
    http.expectOne({method: 'GET', url: URL}).flush(inspections);
    await flushQueryAsync(2);
  }

  const element = () => harness.routeNativeElement!;
  const textOf = (part: Element | null | undefined) => part?.textContent.replace(/\s+/g, ' ').trim() ?? '';
  const card = (title: string) => textOf([...element().querySelectorAll('section')].find(section => textOf(section.querySelector('h3')) === title));
  const steps = () => [...element().querySelectorAll('app-moon-place-steps li')].map(textOf);

  it('shows both sides, now and at the last sync, with Moon+\'s files as they are', async () => {
    await show(INSPECTION);

    expect(textOf(element().querySelector('h2'))).toBe('Ulysses.epub');
    expect(textOf(element())).toContain('On the phone: Ulysses_2.epub');
    expect(card('Moon+ now')).toContain('17386*15@0#24956:33.8%');
    expect(card('Moon+ now')).toContain('Chapter 15, part 0, character 24956');
    expect(card('Grimmory now')).toContain('epubcfi(/6/30!/4/90,/1:0,/1:80)');
    expect(card('Grimmory now')).toContain('Grimmory is');
    expect(card('Grimmory now')).toContain('15@0#26100');
    expect(card('Grimmory now')).not.toContain('another file');
    expect(card('Moon+ at the last sync')).toContain('17386*15@0#0:32.6%');
    expect(card('Grimmory at the last sync')).toContain('epubcfi(/6/30!/4/2/1:0)');
    expect(element().querySelector('pre')!.textContent).toBe('1000\nindent:true\ntrim:true');
  });

  it('shows each step to the place in Grimmory', async () => {
    await show(INSPECTION);

    expect(steps()).toEqual([
      expect.stringContaining('Without blank space. A highlight in Moon+ confirms it.'),
      expect.stringMatching(/chapter 15.*XII.*14: OEBPS\/xii\.xhtml, from character 310.*Parts ?4/),
      expect.stringMatching(/Characters 0 to 100120.*Character 24956 of 91000.*24990.*citizen, to the point/),
      expect.stringMatching(/14: OEBPS\/xii\.xhtml.*25013.*citizen, in the file/),
      expect.stringMatching(/epubcfi\(\/6\/30!\/4\/88\/1:12\).*Exact ?Yes/),
      expect.stringContaining('34.1%'),
    ]);
  });

  it('says why a step leads nowhere, after the last one that worked', async () => {
    await show({
      ...INSPECTION,
      conversion: {steps: {...STEPS, chunk: null, section: null, place: null, failure: 'NO_CHUNK', detail: 'more about it'}, page: null, percent: 33.8},
    });

    expect(steps()).toEqual([
      expect.stringContaining('How Moon+ shows the book'),
      expect.stringContaining('Moon+\'s chapter 15'),
      'The chapter has no such part. more about it',
      expect.stringMatching(/33\.8%.*a sync takes over the percentage alone/),
    ]);
  });

  it('says when a sync wouldn\'t use the exact place', async () => {
    await show(INSPECTION);
    expect(steps().at(-1)).not.toContain('is off');
    TestBed.inject(QueryClient).setQueryData(moonSyncQueryKeys.inspection(3), [{...INSPECTION, exact: false}]);
    await flushQueryAsync(2);

    expect(steps().at(-1)).toContain('Exact position in Grimmory is off for this format');
    TestBed.inject(QueryClient).setQueryData(moonSyncQueryKeys.inspection(3), [{...INSPECTION, synced: false, exact: false}]);
    await flushQueryAsync(2);
    expect(steps().at(-1)).toContain('The progress of this file isn\'t synced right now');
    expect(steps().at(-1)).not.toContain('is off for this format');
  });

  it('says that a dry run takes nothing over, and what else is in the way', async () => {
    await show({...INSPECTION, dryRun: true, exact: false});

    expect(steps().at(-1)).toMatch(/This is a dry run.*Exact position in Grimmory is off/);
  });

  it('says that Grimmory sent the position in Moon+\'s file', async () => {
    await show(INSPECTION);
    expect(card('Moon+ now')).not.toContain('it sent this position');
    TestBed.inject(QueryClient).setQueryData(moonSyncQueryKeys.inspection(3), [{...INSPECTION, position: {...INSPECTION.position!, sentByGrimmory: true}}]);
    await flushQueryAsync(2);

    expect(card('Moon+ now')).toContain('it sent this position, so the phone can still be somewhere else');
  });

  it('says that the file wasn\'t read here at the last sync', async () => {
    await show({...INSPECTION, state: {...INSPECTION.state!, grimmoryPosition: null, grimmoryPercent: null}});

    expect(card('Grimmory at the last sync')).toContain('This file wasn\'t read in Grimmory.');
    expect(card('Grimmory at the last sync')).not.toContain('0%');
  });

  it('shows another place that the reader opens only when it goes there', async () => {
    const shared = INSPECTION.grimmory.book!;
    const withShared = (book: typeof shared) => ({...INSPECTION, grimmory: {...INSPECTION.grimmory, book}});
    await show(withShared({...shared, percent: 80}));
    expect(card('Grimmory now')).not.toContain('another file');
    TestBed.inject(QueryClient).setQueryData(moonSyncQueryKeys.inspection(3), [withShared({...shared, position: 'epubcfi(/6/2!/4/2/1:0)'})]);
    await flushQueryAsync(2);

    expect(card('Grimmory now')).toMatch(/another file of the book was read last.*epubcfi\(\/6\/2!\/4\/2\/1:0\)/);
  });

  it('gives the page of a PDF', async () => {
    await show({
      ...INSPECTION, type: 'PDF', renderMode: null,
      position: {...INSPECTION.position!, chapter: null, split: null, offset: null, page: 22},
      conversion: {steps: null, page: 23, percent: 6.8},
      grimmory: {file: {position: '100', href: null, percent: 29.6, readAt: '2026-12-26T09:00:00Z'}, book: null, text: null, inMoon: null, pageInMoon: 99},
    });

    expect(card('Moon+ now')).toContain('Page 22, counted from 0');
    expect(card('Grimmory now')).toMatch(/In Moon\+ ?Page 99, counted from 0/);
    expect(steps()).toEqual([expect.stringMatching(/Page ?23.*6\.8%$/)]);
  });

  it('says that a PDF has no such page', async () => {
    await show({
      ...INSPECTION, type: 'PDF', renderMode: null,
      position: {...INSPECTION.position!, chapter: null, split: null, offset: null, page: 400},
      conversion: {steps: null, page: null, percent: 98.2},
    });

    expect(steps()[0]).toContain('The PDF has no such page');
    expect(steps()[1]).toContain('Without an exact place, a sync takes over the percentage alone');
  });

  it('shows Grimmory\'s side when Moon+\'s folder can\'t be read', async () => {
    await show({
      ...INSPECTION, problem: 'UNREACHABLE', positionFile: null, notesFile: null, position: null,
      conversion: null, state: null, grimmory: {file: null, book: INSPECTION.grimmory.book, text: null, inMoon: null, pageInMoon: null},
    });

    expect(textOf(element())).toContain('The server can\'t reach Google Drive.');
    expect(card('Moon+ now')).toContain('It couldn\'t be read.');
    expect(textOf(element().querySelector('app-moon-place-steps'))).toBe('There is no position of Moon+\'s to follow.');
    expect(card('Grimmory now')).toMatch(/This file wasn't read in Grimmory\. ?Where the reader opens it: another file/);
    expect(card('Moon+ at the last sync')).toContain('This file was never synced, or only in a dry run.');
  });

  it('gives Moon+\'s percentage when the book can\'t be read', async () => {
    await show({...INSPECTION, renderMode: null, bookError: 'zip END header not found', conversion: {steps: null, page: null, percent: 33.8}});

    expect(textOf(element().querySelector('app-moon-place-steps'))).toContain('zip END header not found');
    expect(steps()).toEqual([expect.stringContaining('33.8%')]);
  });

  it('says that there is nothing to show', async () => {
    await show();

    expect(textOf(element())).toContain('There is nothing to show');
  });

  it('looks again when asked, and only reads', async () => {
    await show(INSPECTION);

    [...element().querySelectorAll('button')].find(button => textOf(button) === 'Look again')!.click();
    await flushQueryAsync(2);
    http.expectOne({method: 'GET', url: URL}).flush([{...INSPECTION, fileName: 'Ulysses (new).epub'}]);
    await flushQueryAsync(2);

    expect(textOf(element().querySelector('h2'))).toBe('Ulysses (new).epub');
  });

  it('says when it fails', async () => {
    harness = await RouterTestingHarness.create('/book/3/moon-sync');
    await flushQueryAsync(2);
    http.expectOne(URL).flush(null, {status: 500, statusText: 'Server Error'});
    await flushQueryAsync(2);

    expect(textOf(element().querySelector('app-message'))).toBe('Couldn\'t inspect this book. The server\'s log has the details.');
  });
});
