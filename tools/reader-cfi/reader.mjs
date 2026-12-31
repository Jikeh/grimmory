// What capture.mjs, pages.mjs and selections.mjs share: a server with the reader's code and the books, for the headless browser.

import { createReadStream, existsSync, readdirSync } from 'node:fs';
import { createServer } from 'node:http';
import { join } from 'node:path';

/** @returns the address of a page of the reader's origin, and how to stop. The reader's code is at /foliate, the books at /books. */
export async function serve(foliate, books) {
  const server = createServer((request, response) => {
    const path = decodeURIComponent(new URL(request.url, 'http://localhost').pathname);
    if (path === '/') {
      // As Grimmory's own page. A section taken as HTML that doesn't say its encoding is read in this one.
      response.setHeader('content-type', 'text/html; charset=utf-8');
      response.end('<!doctype html>');
      return;
    }
    const [, root, ...rest] = path.split('/');
    const file = join(root === 'books' ? books : foliate, ...rest);
    if (!existsSync(file)) {
      response.statusCode = 404;
      response.end();
      return;
    }
    response.setHeader('content-type', file.endsWith('.js') ? 'text/javascript' : 'application/octet-stream');
    createReadStream(file).pipe(response);
  });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  return { url: `http://127.0.0.1:${server.address().port}/`, close: () => server.close() };
}

export function booksIn(folder) {
  return readdirSync(folder).filter((file) => /\.(epub|mobi|azw3?)$/i.test(file)).sort();
}
