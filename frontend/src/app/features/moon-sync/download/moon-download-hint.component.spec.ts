import {HttpTestingController} from '@angular/common/http/testing';
import {type ComponentFixture, TestBed} from '@angular/core/testing';
import {afterEach, beforeEach, describe, expect, it} from 'vitest';

import {API_CONFIG} from '../../../core/config/api-config';
import {createAuthServiceStub, createQueryClientHarness, flushQueryAsync} from '../../../core/testing/query-testing';
import {getTranslocoModule} from '../../../core/testing/transloco-testing';
import {AuthService} from '../../../shared/service/auth.service';
import {UserService} from '../../settings/user-management/user.service';
import type {MoonBookLink} from '../data/moon-sync.models';
import {MoonDownloadHintComponent} from './moon-download-hint.component';

const LINKED: MoonBookLink = {
  bookId: 3, bookTitle: 'Dune', bookFileId: 30, fileName: 'Dune.pdf', state: 'LINKED', moonFileName: 'Dune - Frank Herbert.pdf',
  matchedAt: '2026-12-23T10:00:00Z', synced: true, outdatedHighlights: 0,
};

describe('MoonDownloadHintComponent', () => {
  let fixture: ComponentFixture<MoonDownloadHintComponent>;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [MoonDownloadHintComponent, getTranslocoModule()],
      providers: [
        ...createQueryClientHarness().providers,
        {provide: AuthService, useValue: createAuthServiceStub()},
        {provide: UserService, useValue: {}},
      ],
    });
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    http.verify();
    TestBed.resetTestingModule();
  });

  async function show(...links: readonly MoonBookLink[]): Promise<string> {
    fixture = TestBed.createComponent(MoonDownloadHintComponent);
    fixture.componentRef.setInput('bookId', 3);
    await flushQueryAsync(2);
    http.expectOne(`${API_CONFIG.BASE_URL}/api/v1/moon-sync/books/3/links`).flush(links);
    await flushQueryAsync(2);
    return element().textContent;
  }

  const element = () => fixture.nativeElement as HTMLElement;

  it('says which PDF to download again, and for how many highlights', async () => {
    const text = await show(LINKED, {...LINKED, bookFileId: 31, fileName: 'Dune (scan).pdf', outdatedHighlights: 4});

    expect(text).toContain('Download this PDF again in Moon+');
    expect(text).toContain('deleted here: 4.');
    expect(text).toContain('Dune (scan).pdf');
    expect(text).not.toContain('Dune.pdf');
    expect(element().classList).not.toContain('hidden');
  });

  it('shows nothing while the phone has everything', async () => {
    expect((await show(LINKED)).trim()).toBe('');
    expect(element().classList).toContain('hidden');
  });
});
