import {HttpTestingController} from '@angular/common/http/testing';
import {type ComponentFixture, TestBed} from '@angular/core/testing';
import {afterEach, beforeEach, describe, expect, it} from 'vitest';

import {API_CONFIG} from '../../../core/config/api-config';
import {createAuthServiceStub, createQueryClientHarness, flushQueryAsync} from '../../../core/testing/query-testing';
import {getTranslocoModule} from '../../../core/testing/transloco-testing';
import {AuthService} from '../../../shared/service/auth.service';
import {UserService} from '../../settings/user-management/user.service';
import type {MoonBookLink} from '../data/moon-sync.models';
import {MoonBookLinksComponent} from './moon-book-links.component';

const LINKED: MoonBookLink = {
  bookId: 3, bookTitle: 'Dune', bookFileId: 30, fileName: 'Dune.epub', state: 'LINKED', moonFileName: 'Dune - Frank Herbert.epub',
  strategy: 'TITLE_AUTHOR', confidence: 1, matchedAt: '2026-12-23T10:00:00Z',
};
const NOT_LINKED: MoonBookLink = {
  ...LINKED, bookFileId: 31, fileName: 'Dune.pdf', state: 'NOT_LINKED', moonFileName: null, strategy: null, confidence: null, matchedAt: null,
};

describe('MoonBookLinksComponent', () => {
  let fixture: ComponentFixture<MoonBookLinksComponent>;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [MoonBookLinksComponent, getTranslocoModule()],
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

  async function show(links: readonly MoonBookLink[]): Promise<string[]> {
    fixture = TestBed.createComponent(MoonBookLinksComponent);
    fixture.componentRef.setInput('bookId', 3);
    await flushQueryAsync(2);
    http.expectOne(`${API_CONFIG.BASE_URL}/api/v1/moon-sync/books/3/links`).flush(links);
    await flushQueryAsync();
    return [...(fixture.nativeElement as HTMLElement).querySelectorAll('li')]
      .map(item => [...item.children].map(part => part.textContent.trim()).join(' '));
  }

  it('shows the state, the Moon+ file and how it was matched', async () => {
    expect(await show([LINKED])).toEqual(['Moon+: Linked Dune - Frank Herbert.epub, matched by title and author']);
  });

  it('names the format when the book has several files', async () => {
    expect(await show([LINKED, NOT_LINKED])).toEqual([
      'Moon+ (EPUB): Linked Dune - Frank Herbert.epub, matched by title and author',
      'Moon+ (PDF): Not linked',
    ]);
  });

  it('shows nothing when sync is off or not the user\'s', async () => {
    expect(await show([])).toEqual([]);
    expect((fixture.nativeElement as HTMLElement).textContent.trim()).toBe('');
  });
});
