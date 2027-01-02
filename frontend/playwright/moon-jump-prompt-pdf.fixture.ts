import type {Page} from '@playwright/test';

import {type MoonRequests, type MoonScenario, routeReader} from './moon-jump-prompt.fixture';

const PAGES = 40;

type PdfScenario = MoonScenario & {
  pdfProgress: {page: number | null; percentage: number; percentageInFile?: number};
  pdfReaderSetting: Record<string, unknown>;
  /** Of each page, as wide and as high. */
  pageSize: [number, number];
};

/** What the reader did, for the test to look at. `savedPages` has each page that it saved, in that order. */
type PdfRequests = MoonRequests & {savedPages: number[]};

/** Blank pages. */
function makePdf(pages: number, [width, height]: [number, number]): Buffer {
  const objects = [
    '<</Type/Catalog/Pages 2 0 R>>',
    `<</Type/Pages/Count ${pages}/Kids[${Array.from({length: pages}, (_, index) => `${index + 3} 0 R`).join(' ')}]>>`,
    ...Array.from({length: pages}, () => `<</Type/Page/Parent 2 0 R/MediaBox[0 0 ${width} ${height}]>>`),
  ];
  let file = '%PDF-1.4\n';
  const offsets = objects.map((object, index) => {
    const offset = file.length;
    file += `${index + 1} 0 obj${object}endobj\n`;
    return offset;
  });
  const table = file.length;
  file += `xref\n0 ${objects.length + 1}\n0000000000 65535 f \n${offsets.map(offset => `${String(offset).padStart(10, '0')} 00000 n \n`).join('')}`;
  file += `trailer<</Root 1 0 R/Size ${objects.length + 1}>>\nstartxref\n${table}\n%%EOF\n`;
  return Buffer.from(file, 'latin1');
}

/** Grimmory is on page 5, and Moon+ was read on to page 20. */
export function createPdfScenario(): PdfScenario {
  return {
    pdfProgress: {page: 5, percentage: 12.5},
    pdfReaderSetting: {},
    pageSize: [400, 600],
    sync: {synced: true, waitSeconds: 30, highlights: false},
    moonFirst: [],
    moon: {
      undone: false,
      ask: true,
      moonPlace: '19',
      cfi: null,
      page: 20,
      percent: 50,
      chapter: null,
      readAt: new Date(Date.now() - 2 * 3_600_000).toISOString(),
      skipped: null,
      grimmoryPercent: 12.5,
      readerPlaceKept: true,
      sentToMoon: true,
      pagesSentToMoon: true,
      dryRun: false,
    },
    fileArrives: Promise.resolve(),
    moonAnswers: Promise.resolve(),
  };
}

/** @param alsoAnswer registers what else is asked for, before the PDF opens */
export async function openPdf(page: Page, scenario: PdfScenario, alsoAnswer: () => Promise<void> = () => Promise.resolve()): Promise<PdfRequests> {
  const savedPages: number[] = [];
  const requests = await routeReader(page, scenario, {
    book: {
      primaryFile: {id: 11, bookId: 1, bookType: 'PDF', fileName: 'blank.pdf'},
      metadata: {bookId: 1, title: 'Blank'},
      pdfProgress: scenario.pdfProgress,
    },
    file: {contentType: 'application/pdf', body: makePdf(PAGES, scenario.pageSize)},
    userSettings: {perBookSetting: {pdf: 'Global'}, pdfReaderSetting: scenario.pdfReaderSetting},
    answers: {'GET /api/v1/pdf-annotations/book/1': null, 'PUT /api/v1/books/1/viewer-setting': {}},
    save: ({pdfProgress}) => savedPages.push((pdfProgress as {page: number}).page),
  });
  await alsoAnswer();
  await page.goto('/pdf-reader/book/1');
  return {...requests, savedPages};
}
