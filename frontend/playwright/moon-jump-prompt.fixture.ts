import {readFileSync} from 'node:fs';
import {join} from 'node:path';

import type {Page, Route} from '@playwright/test';

import {seedAuthenticatedSession} from './login-and-books.fixture';

/** A book of the backend's tests. Its twelfth chapter has 39 sections: a heading and 60 paragraphs each. */
const EPUB = readFileSync(join(__dirname, '../../backend/src/test/resources/moonsync/books/edge-cases.epub'));
const LONG_CHAPTER = 'epubcfi(/6/24!/4';
const READER = '/api/v1/moon-sync/books/1/files/11/reader';

type MoonJumpScenario = MoonScenario & {
  epubProgress: {cfi: string; percentage: number};
};

/** What Moon+ sync answers a reader. */
export type MoonScenario = {
  sync: {synced: boolean; waitSeconds: number; highlights: boolean};
  moon: Record<string, unknown> | null;
  /** What it answers before that, one after the other. */
  moonFirst: (Record<string, unknown> | null)[];
  /** The book isn't loaded before this is settled. */
  fileArrives: Promise<void>;
  /** Moon+ doesn't answer before this is settled. */
  moonAnswers: Promise<void>;
};

/** What the reader told Moon+ sync, for the test to look at. */
export type MoonRequests = {
  openings: unknown[];
  answers: string[];
};

/** And what it saved. */
type MoonJumpRequests = MoonRequests & {
  hasSaved: () => boolean;
  /** The place that the reader saved last. */
  savedCfi: () => string | undefined;
  /** The last section of the long chapter that the reader saved as the place it is at. */
  savedSection: () => number | null;
};

/** A place late enough in a section that the page it is on, of 32 paragraphs, begins there, too. */
export function sectionCfi(section: number): string {
  return `${LONG_CHAPTER}/${2 * ((section - 1) * 61 + 40)})`;
}

/** The section of a page's first line. The reader gives a page as a range: `epubcfi(/6/24!/4,/126/1:0,/190/1:71)`. */
function sectionOf(cfi: string): number | null {
  const element = cfi.startsWith(LONG_CHAPTER) ? /^,?\/(\d+)/.exec(cfi.slice(LONG_CHAPTER.length)) : null;
  return element ? Math.floor((Number(element[1]) / 2 - 1) / 61) + 1 : null;
}

function asJson(route: Route, body: unknown): Promise<void> {
  return route.fulfill({status: 200, contentType: 'application/json', body: JSON.stringify(body)});
}

/** Grimmory is in section 2, and Moon+ was read on to section 20. */
export function createMoonJumpScenario(): MoonJumpScenario {
  return {
    epubProgress: {cfi: sectionCfi(2), percentage: 7},
    sync: {synced: true, waitSeconds: 30, highlights: false},
    moonFirst: [],
    moon: {
      undone: false,
      ask: true,
      moonPlace: '11@4#24956',
      cfi: sectionCfi(20),
      page: null,
      percent: 48.7,
      chapter: 'A chapter Moon+ splits',
      readAt: new Date(Date.now() - 2 * 3_600_000).toISOString(),
      skipped: null,
      grimmoryPercent: 7,
      readerPlaceKept: true,
      sentToMoon: true,
      pagesSentToMoon: true,
      dryRun: false,
    },
    fileArrives: Promise.resolve(),
    moonAnswers: Promise.resolve(),
  };
}

export async function openBook(page: Page, scenario: MoonJumpScenario): Promise<MoonJumpRequests> {
  const savedCfis: string[] = [];
  const moon = await routeReader(page, scenario, {
    book: {
      primaryFile: {id: 11, bookId: 1, bookType: 'EPUB', fileName: 'edge-cases.epub'},
      metadata: {bookId: 1, title: 'Edge cases'},
      epubProgress: scenario.epubProgress,
    },
    file: {contentType: 'application/epub+zip', body: EPUB},
    userSettings: {perBookSetting: {epub: 'Global'}, ebookReaderSetting: {flow: 'paginated'}},
    answers: {
      'GET /api/v1/custom-fonts': [],
      'GET /api/v1/annotations/book/1': [],
      'GET /api/v2/book-notes/book/1': [],
    },
    save: ({epubProgress}) => savedCfis.push((epubProgress as {cfi: string}).cfi),
  });
  await page.goto('/ebook-reader/book/1');
  return {
    ...moon,
    hasSaved: () => savedCfis.length > 0,
    savedCfi: () => savedCfis.at(-1),
    savedSection: () => sectionOf(savedCfis.at(-1) ?? ''),
  };
}

/** Another tab is in front for some time, as far as the page can tell. */
export async function switchTabs(page: Page, seconds: number): Promise<void> {
  await page.evaluate(milliseconds => {
    const show = (isShown: boolean) => {
      Object.defineProperty(document, 'hidden', {configurable: true, value: !isShown});
      document.dispatchEvent(new Event('visibilitychange'));
    };
    show(false);
    const now = Date.now.bind(Date);
    Date.now = () => now() + milliseconds;
    show(true);
  }, seconds * 1000);
}

/** Answers what any reader asks for when it opens book 1, whose file has the ID 11. */
export async function routeReader(page: Page, scenario: MoonScenario, reader: {
  book: Record<string, unknown>;
  file: {contentType: string; body: Buffer};
  userSettings: Record<string, unknown>;
  /** To what only this reader asks for. */
  answers: Record<string, unknown>;
  save: (progress: Record<string, unknown>) => void;
}): Promise<MoonRequests> {
  const requests: MoonRequests = {openings: [], answers: []};
  const book = {
    id: 1,
    libraryId: 1,
    libraryName: 'Main Library',
    ...reader.book,
    shelves: [],
    readStatus: 'READING',
  };
  const user = {
    id: 1,
    username: 'tester',
    name: 'Test Reader',
    assignedLibraries: [{id: 1, name: 'Main Library'}],
    permissions: {admin: true},
    userSettings: reader.userSettings,
  };
  const answers: Record<string, unknown> = {
    'HEAD /api/public/settings': {},
    'GET /api/v1/setup/status': {data: true},
    'GET /api/v1/public-settings': {oidcEnabled: false, remoteAuthEnabled: false, oidcProviderDetails: null, oidcForceOnlyMode: false},
    'GET /api/v1/settings': {},
    'GET /api/v1/users/me': user,
    'GET /api/metadata/tasks/active': [],
    'GET /api/v1/bookdrop/notification': {pendingCount: 0, totalCount: 0},
    'GET /api/v1/shelves': [],
    'GET /api/magic-shelves': [],
    'GET /api/v1/libraries': [],
    'GET /api/v1/libraries/health': {},
    'GET /api/v1/books/1': book,
    'GET /api/v1/books/1/viewer-setting': {},
    'GET /api/v1/bookmarks/book/1': [],
    [`GET ${READER}`]: scenario.sync,
    ...reader.answers,
  };

  await seedAuthenticatedSession(page);
  await page.route('**/api/**', async route => {
    const request = route.request();
    const call = `${request.method()} ${new URL(request.url()).pathname}`;

    if (call in answers) {
      await asJson(route, answers[call]);
    } else if (call === 'GET /api/v1/books/1/content') {
      await scenario.fileArrives;
      await route.fulfill({status: 200, ...reader.file});
    } else if (call === 'POST /api/v1/books/progress') {
      reader.save(request.postDataJSON());
      await route.fulfill({status: 204});
    } else if (call === `POST ${READER}/open`) {
      requests.openings.push(request.postDataJSON());
      await scenario.moonAnswers;
      await asJson(route, scenario.moonFirst.length ? scenario.moonFirst.shift() : scenario.moon);
    } else if (call === `POST ${READER}/jump`) {
      requests.answers.push('jump');
      await asJson(route, []);
    } else if (call === `POST ${READER}/stay`) {
      requests.answers.push('stay');
      await asJson(route, []);
    } else {
      throw new Error(`Unhandled moon-jump-prompt route: ${call}`);
    }
  });

  return requests;
}
