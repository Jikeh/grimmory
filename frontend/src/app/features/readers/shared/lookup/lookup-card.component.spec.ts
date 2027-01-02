import {provideZonelessChangeDetection} from '@angular/core';
import {type ComponentFixture, TestBed} from '@angular/core/testing';
import {provideTanStackQuery, QueryClient} from '@tanstack/angular-query';
import {afterEach, beforeEach, describe, expect, it, type MockInstance, vi} from 'vitest';

import {flushQueryAsync} from '../../../../core/testing/query-testing';
import {getTranslocoModule} from '../../../../core/testing/transloco-testing';
import dont from './fixtures/free-dictionary-dont.json';
import lookUp from './fixtures/free-dictionary-look-up.json';
import notFound from './fixtures/free-dictionary-not-found.json';
import {LookupCardComponent} from './lookup-card.component';

const FREE_DICTIONARY = 'https://api.dictionaryapi.dev/api/v2/entries/en/';
const ANCHOR = new DOMRect(500, 300, 60, 20);

describe('LookupCardComponent', () => {
  const fetchSpy = vi.fn<(url: string, init: RequestInit) => Promise<Response>>();
  const closed = vi.fn();
  const onDocument = vi.fn();
  let opener: HTMLButtonElement;
  let fixture: ComponentFixture<LookupCardComponent>;

  beforeEach(() => {
    setTouchScreen(false);
    // jsdom has no layout, and what has no size can't be focused.
    vi.spyOn(Element.prototype, 'getClientRects').mockReturnValue([new DOMRect(0, 0, 10, 10)] as unknown as DOMRectList);
    vi.stubGlobal('fetch', fetchSpy);
    fetchSpy.mockResolvedValue(json(notFound, 404));
    TestBed.configureTestingModule({
      imports: [LookupCardComponent, getTranslocoModule()],
      // As in main.ts: a lookup must not take these over.
      providers: [provideZonelessChangeDetection(), provideTanStackQuery(() => new QueryClient({
        defaultOptions: {queries: {staleTime: Infinity, retry: 2, refetchOnWindowFocus: true}},
      }))],
    });
    opener = document.createElement('button');
    document.body.append(opener);
    opener.focus();
    document.addEventListener('keydown', onDocument);
  });

  afterEach(() => {
    document.removeEventListener('keydown', onDocument);
    TestBed.resetTestingModule();
    opener.remove();
    vi.restoreAllMocks();
    vi.resetAllMocks();
  });

  function setTouchScreen(isTouchScreen: boolean): void {
    vi.stubGlobal('matchMedia', (query: string) => ({
      matches: isTouchScreen && query === '(pointer: coarse)', addListener: vi.fn(), removeListener: vi.fn(),
    }));
  }

  function json(body: unknown, status = 200): Response {
    return new Response(JSON.stringify(body), {status, headers: {'Content-Type': 'application/json'}});
  }

  /** Answers as Free Dictionary does, which has an entry for these words only. */
  function knows(entries: Record<string, unknown>): void {
    fetchSpy.mockImplementation(async url => {
      const word = decodeURIComponent(url.slice(FREE_DICTIONARY.length));
      return word in entries ? json(entries[word]) : json(notFound, 404);
    });
  }

  async function open(text: string, anchor = ANCHOR): Promise<void> {
    fixture = TestBed.createComponent(LookupCardComponent);
    fixture.componentRef.setInput('text', text);
    fixture.componentRef.setInput('book', {title: 'Ulysses', authors: ['James Joyce'], language: 'English'});
    fixture.componentRef.setInput('anchor', anchor);
    fixture.componentInstance.closed.subscribe(closed);
    await flushQueryAsync();
  }

  async function reopen(text: string): Promise<void> {
    fixture.destroy();
    await open(text);
  }

  const card = () => document.querySelector<HTMLElement>('[role=dialog]')!;
  const pane = () => card().closest<HTMLElement>('.cdk-overlay-pane')!;
  const content = () => card().textContent.replace(/\s+/g, ' ').trim();
  const askedWords = () => fetchSpy.mock.calls.map(([url]) => url);

  it('shows the definition of the selected word', async () => {
    knows({"don't": dont});

    await open("don't");

    expect(askedWords()).toEqual([`${FREE_DICTIONARY}don't`]);
    expect(content()).toContain('Free Dictionary');
    expect(content()).toContain('/dəʊnt/');
    expect(content()).toContain('verb');
    expect(content()).toContain('Do not (negative auxiliary).');
    expect(content()).toContain("Don't you think mom's awfully busy today?");
    expect(content(), 'of its second entry').toContain('(archaic) Contraction of done + it.');
    expect(card().querySelectorAll('li')).toHaveLength(6);
  });

  it('names what it is and what it was opened for', async () => {
    knows({"don't": dont});

    await open('“Don’t,”');

    expect(card().getAttribute('aria-label')).toBe('Look up ““Don’t,””');
    expect([...card().querySelectorAll('[role=tab]')].map(tab => tab.textContent.trim())).toEqual(['Define']);
    expect(card().querySelector('[role=tab]')!.getAttribute('aria-selected')).toBe('true');
    expect(card().querySelector('[role=tabpanel]')!.textContent).toContain('Free Dictionary');
  });

  describe('asks for the word as dictionaries have it', () => {
    it.each([
      ['without punctuation and quotes around it', '“house,”', ['house']],
      ['without soft hyphens', 'dic\u00ADtion\u00ADary', ['dictionary']],
      ['with plain apostrophes', 'don’t', ["don't"]],
      ['with plain hyphens', 'well\u2011known', ['well-known']],
      ['with single spaces', 'look \u00A0\n up', ['look%20up']],
      ['with accents in one piece', 'cafe\u0301', ['caf%C3%A9']],
      ['in lower case first, then as selected', 'Paris', ['paris', 'Paris']],
    ])('%s', async (_, selected, asked) => {
      await open(selected);

      expect(askedWords()).toEqual(asked.map(word => FREE_DICTIONARY + word));
    });

    it('and not as selected if lower case has an entry', async () => {
      knows({'look up': lookUp});

      await open('Look up');

      expect(askedWords()).toEqual([`${FREE_DICTIONARY}look%20up`]);
      expect(content()).toContain('To have better prospects.');
    });

    it('and shows what only the word as selected has', async () => {
      knows({"Don't": dont});

      await open("Don't");

      expect(content()).toContain('Do not (negative auxiliary).');
    });
  });

  it('names the provider while it waits', async () => {
    fetchSpy.mockReturnValue(new Promise(() => undefined));

    await open('house');

    expect(card().querySelector('[role=status]')!.getAttribute('aria-label')).toBe('Looking up in Free Dictionary…');
  });

  it('says that the provider has no entry', async () => {
    await open('“Zzzqqq”');

    expect(content()).toContain('Free Dictionary has no entry for “Zzzqqq”.');
    expect(card().querySelector('[role=alert]')).toBeNull();
  });

  describe('says that the provider failed', () => {
    const expectFailure = () => expect(card().querySelector('[role=alert]')?.textContent).toContain('Free Dictionary can\'t be reached');

    it.each<[string, () => Promise<Response>]>([
      ['when it answers with an error', () => Promise.resolve(json({}, 500))],
      ['when it answers with something else', () => Promise.resolve(new Response('<html></html>'))],
      ['when there is no network', () => Promise.reject(new TypeError('Failed to fetch'))],
    ])('%s, without asking again', async (_, answer) => {
      fetchSpy.mockImplementation(answer);

      await open('house');

      expectFailure();
      window.dispatchEvent(new Event('visibilitychange'));
      window.dispatchEvent(new Event('offline'));
      window.dispatchEvent(new Event('online'));
      await flushQueryAsync();
      expect(fetchSpy).toHaveBeenCalledOnce();
    });

    it('at once when the browser knows that it is offline', async () => {
      window.dispatchEvent(new Event('offline'));
      fetchSpy.mockRejectedValue(new TypeError('Failed to fetch'));

      await open('house');
      window.dispatchEvent(new Event('online'));

      expectFailure();
    });

    it.each([
      ['never answers', (signal: AbortSignal) => rejectOnAbort(signal)],
      ['never ends its answer', (signal: AbortSignal) => Promise.resolve(new Response(new ReadableStream({
        start: controller => signal.addEventListener('abort', () => controller.error(signal.reason)),
      })))],
    ])('when it %s, after 15 seconds', async (_, answer) => {
      const timeLimit = new AbortController();
      const timeout = vi.spyOn(AbortSignal, 'timeout').mockReturnValue(timeLimit.signal);
      fetchSpy.mockImplementation((_url, {signal}) => answer(signal!));

      await open('house');
      expect(timeout).toHaveBeenCalledExactlyOnceWith(15_000);
      expect(content()).toContain('Looking up in Free Dictionary…');
      timeLimit.abort(new DOMException('The operation timed out', 'TimeoutError'));
      await flushQueryAsync();

      expectFailure();
    });

    it('until it is opened again', async () => {
      fetchSpy.mockResolvedValueOnce(json({}, 500));
      await open("don't");
      expectFailure();

      knows({"don't": dont});
      await reopen("don't");

      expect(content()).toContain('Do not (negative auxiliary).');
    });
  });

  it('asks only once in a session', async () => {
    knows({"don't": dont});
    await open("don't");

    await reopen("don't");

    expect(content()).toContain('Do not (negative auxiliary).');
    expect(fetchSpy).toHaveBeenCalledOnce();
  });

  it('gives up a request that nobody waits for any more', async () => {
    fetchSpy.mockImplementation((_url, {signal}) => rejectOnAbort(signal!));
    await open('house');

    fixture.destroy();
    await flushQueryAsync();

    expect(fetchSpy.mock.calls[0][1].signal!.aborted).toBe(true);
  });

  describe('plays', () => {
    let play: MockInstance<HTMLMediaElement['play']>;
    let pause: MockInstance<HTMLMediaElement['pause']>;
    const playButtons = () => card().querySelectorAll<HTMLButtonElement>('button[aria-label="Play pronunciation"]');

    beforeEach(() => {
      play = vi.spyOn(HTMLMediaElement.prototype, 'play').mockResolvedValue();
      pause = vi.spyOn(HTMLMediaElement.prototype, 'pause').mockReturnValue();
      knows({"don't": dont, 'house': [{...dont[0], phonetics: [{text: '/haʊs/', audio: ''}]}]});
    });

    it('the recording of an entry', async () => {
      await open("don't");
      expect(playButtons()).toHaveLength(2);

      playButtons()[1].click();

      expect(play.mock.contexts.map(audio => (audio as HTMLAudioElement).src)).toEqual([dont[1].phonetics[1].audio]);
    });

    it('nothing where there is no recording', async () => {
      await open('house');

      expect(content()).toContain('Do not (negative auxiliary).');
      expect(playButtons()).toHaveLength(0);
    });

    it('and says so when it can\'t', async () => {
      play.mockRejectedValue(new DOMException('', 'NotSupportedError'));
      await open("don't");

      playButtons()[0].click();
      await flushQueryAsync();

      expect(card().querySelector('[role=alert]')!.textContent).toContain('The pronunciation can\'t be played.');
    });

    it('no longer than it is open', async () => {
      await open("don't");
      playButtons()[0].click();

      fixture.destroy();

      expect(pause).toHaveBeenCalledOnce();
    });
  });

  describe('closes', () => {
    it('with Escape, which nobody else gets', async () => {
      await open('house');

      card().querySelector('[role=tab]')!.dispatchEvent(new KeyboardEvent('keydown', {key: 'Escape', bubbles: true}));

      expect(closed).toHaveBeenCalledOnce();
      expect(onDocument).not.toHaveBeenCalled();
    });

    it('with a click outside, but not with one inside', async () => {
      await open('house');
      card().click();
      expect(closed).not.toHaveBeenCalled();

      document.querySelector<HTMLElement>('.cdk-overlay-backdrop')!.click();

      expect(closed).toHaveBeenCalledOnce();
    });

    it('not with the second click of a double click that opened it', async () => {
      await open('house');

      document.querySelector('.cdk-overlay-backdrop')!.dispatchEvent(new MouseEvent('click', {detail: 2}));

      expect(closed).not.toHaveBeenCalled();
    });

    it('with its button', async () => {
      await open('house');

      card().querySelector<HTMLButtonElement>('button[aria-label=Close]')!.click();

      expect(closed).toHaveBeenCalledOnce();
    });

    it('and leaves nothing behind', async () => {
      await open('house');

      fixture.destroy();

      expect(document.querySelector('.cdk-overlay-backdrop, .cdk-overlay-pane')).toBeNull();
    });
  });

  it('takes the focus, and gives it back', async () => {
    await open('house');
    expect(document.activeElement).toBe(card());

    fixture.destroy();

    expect(document.activeElement).toBe(opener);
  });

  it('keeps the focus when something beside it is pressed', async () => {
    await open('house');

    // Without that, the browser would take the focus away, also for a click that doesn't close the card.
    expect(document.querySelector('.cdk-overlay-backdrop')!.dispatchEvent(new MouseEvent('mousedown', {cancelable: true}))).toBe(false);
  });

  describe('is', () => {
    beforeEach(() => vi.stubGlobal('innerHeight', 800));

    it('below the selection', async () => {
      await open('house', new DOMRect(500, 100, 60, 20));

      expect(pane().style.marginTop).toContain('128px');
      expect(pane().style.marginLeft).toContain('350px');
      expect(pane().style.maxHeight).toContain('100dvh - 136px');
    });

    it('above it where there is more room', async () => {
      await open('house', new DOMRect(500, 700, 60, 20));

      expect(pane().style.marginTop).toBe('');
      expect(pane().style.marginBottom).toContain('108px');
      expect(pane().style.maxHeight).toContain('100dvh - 116px');
    });

    it('over it if it takes the whole height', async () => {
      await open('house', new DOMRect(100, 50, 900, 700));

      expect(pane().style.marginBottom).toContain('8px');
    });

    it('a sheet at the bottom of a touch screen', async () => {
      setTouchScreen(true);

      await open('house', new DOMRect(500, 100, 60, 20));

      expect(pane().style.width).toBe('100%');
      expect(pane().style.marginBottom).toBe('0px');
      expect(pane().style.marginTop).toBe('');
      document.querySelector<HTMLElement>('.cdk-overlay-backdrop')!.click();
      expect(closed).toHaveBeenCalledOnce();
    });
  });
});

/** As `fetch` does that never gets an answer. */
function rejectOnAbort(signal: AbortSignal): Promise<never> {
  return new Promise((_, reject) => signal.addEventListener('abort', () => reject(signal.reason as Error)));
}
