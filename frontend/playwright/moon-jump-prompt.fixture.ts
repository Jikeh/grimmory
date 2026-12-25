import {readFileSync} from 'node:fs';
import {join} from 'node:path';

import type {Page, Route} from '@playwright/test';

/** A book of the backend's tests. Its twelfth chapter has 39 sections: a heading and 60 paragraphs each. */
const EPUB = readFileSync(join(__dirname, '../../backend/src/test/resources/moonsync/books/edge-cases.epub'));
const LONG_CHAPTER = 'epubcfi(/6/24!/4';
const READER = '/api/v1/moon-sync/books/1/files/11/reader';

type MoonJumpScenario = {
  epubProgress: {cfi: string; percentage: number};
  sync: {synced: boolean; waitSeconds: number};
  moon: Record<string, unknown>;
  /** Moon+ doesn't answer before this is settled. */
  moonAnswers: Promise<void>;
};

/** What the reader did, for the test to look at. */
type MoonJumpRequests = {
  openings: unknown[];
  answers: string[];
  hasSaved: () => boolean;
  /** The last section of the long chapter that the reader saved as the place it is at. */
  savedSection: () => number | null;
};

/** A place late enough in a section that the page it is on, of 32 paragraphs, begins there, too. */
function sectionCfi(section: number): string {
  return `${LONG_CHAPTER}/${2 * ((section - 1) * 61 + 40)})`;
}

/** The section of a page's first line. The reader gives a page as a range: `epubcfi(/6/24!/4,/126/1:0,/190/1:71)`. */
function sectionOf(cfi: string): number | null {
  const element = cfi.startsWith(LONG_CHAPTER) ? /^,?\/(\d+)/.exec(cfi.slice(LONG_CHAPTER.length)) : null;
  return element ? Math.floor((Number(element[1]) / 2 - 1) / 61) + 1 : null;
}

function createJwt(): string {
  const encode = (part: Record<string, unknown>) => Buffer.from(JSON.stringify(part)).toString('base64url');
  return `${encode({alg: 'none', typ: 'JWT'})}.${encode({exp: 4_102_444_800, sub: '1'})}.`;
}

function asJson(route: Route, body: unknown): Promise<void> {
  return route.fulfill({status: 200, contentType: 'application/json', body: JSON.stringify(body)});
}

/** Grimmory is in section 2, and Moon+ was read on to section 20. */
export function createMoonJumpScenario(): MoonJumpScenario {
  return {
    epubProgress: {cfi: sectionCfi(2), percentage: 7},
    sync: {synced: true, waitSeconds: 30},
    moon: {
      ask: true,
      moonPlace: '11@4#24956',
      cfi: sectionCfi(20),
      percent: 48.7,
      chapter: 'A chapter Moon+ splits',
      readAt: new Date(Date.now() - 2 * 3_600_000).toISOString(),
      skipped: null,
      sentToMoon: true,
      dryRun: false,
    },
    moonAnswers: Promise.resolve(),
  };
}

export async function openBook(page: Page, scenario: MoonJumpScenario): Promise<MoonJumpRequests> {
  const savedCfis: string[] = [];
  const requests: MoonJumpRequests = {
    openings: [],
    answers: [],
    hasSaved: () => savedCfis.length > 0,
    savedSection: () => sectionOf(savedCfis.at(-1) ?? ''),
  };
  const book = {
    id: 1,
    libraryId: 1,
    libraryName: 'Main Library',
    primaryFile: {id: 11, bookId: 1, bookType: 'EPUB', fileName: 'edge-cases.epub'},
    metadata: {bookId: 1, title: 'Edge cases'},
    epubProgress: scenario.epubProgress,
    shelves: [],
    readStatus: 'READING',
  };
  const user = {
    id: 1,
    username: 'tester',
    name: 'Test Reader',
    assignedLibraries: [{id: 1, name: 'Main Library'}],
    permissions: {admin: true},
    userSettings: {perBookSetting: {epub: 'Global'}, ebookReaderSetting: {flow: 'paginated'}},
  };
  const answers: Record<string, unknown> = {
    'HEAD /api/public/settings': {},
    'GET /api/v1/setup/status': {data: true},
    'GET /api/v1/public-settings': {oidcEnabled: false, remoteAuthEnabled: false, oidcProviderDetails: null, oidcForceOnlyMode: false},
    'GET /api/v1/settings': {},
    'POST /api/v1/auth/refresh': {accessToken: createJwt(), refreshToken: 'refresh-token'},
    'GET /api/v1/users/me': user,
    'GET /api/metadata/tasks/active': [],
    'GET /api/v1/bookdrop/notification': {pendingCount: 0, totalCount: 0},
    'GET /api/v1/shelves': [],
    'GET /api/magic-shelves': [],
    'GET /api/v1/libraries': [],
    'GET /api/v1/libraries/health': {},
    'GET /api/v1/custom-fonts': [],
    'GET /api/v1/books/1': book,
    'GET /api/v1/books/1/viewer-setting': {},
    'GET /api/v1/bookmarks/book/1': [],
    'GET /api/v1/annotations/book/1': [],
    'GET /api/v2/book-notes/book/1': [],
    [`GET ${READER}`]: scenario.sync,
  };

  await page.addInitScript(token => {
    localStorage.setItem('accessToken_Internal', token);
    localStorage.setItem('refreshToken_Internal', 'refresh-token');
  }, createJwt());

  await page.route('**/api/**', async route => {
    const request = route.request();
    const call = `${request.method()} ${new URL(request.url()).pathname}`;

    if (call in answers) {
      await asJson(route, answers[call]);
    } else if (call === 'GET /api/v1/books/1/content') {
      await route.fulfill({status: 200, contentType: 'application/epub+zip', body: EPUB});
    } else if (call === 'POST /api/v1/books/progress') {
      savedCfis.push(request.postDataJSON().epubProgress.cfi);
      await route.fulfill({status: 204});
    } else if (call === `POST ${READER}/open`) {
      requests.openings.push(request.postDataJSON());
      await scenario.moonAnswers;
      await asJson(route, scenario.moon);
    } else if (call === `POST ${READER}/jump`) {
      requests.answers.push('jump');
      await asJson(route, {place: scenario.moon, entries: []});
    } else if (call === `POST ${READER}/stay`) {
      requests.answers.push('stay');
      await asJson(route, []);
    } else {
      throw new Error(`Unhandled moon-jump-prompt route: ${call}`);
    }
  });

  await page.goto('/ebook-reader/book/1');
  return requests;
}
