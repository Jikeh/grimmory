const ANSWER_TIMEOUT = 15_000;

/** Asks a provider from the browser. The time limit is for the whole answer: reading its body fails, too, once it is over. */
export function askProvider(url: string, signal: AbortSignal): Promise<Response> {
  return fetch(url, {signal: AbortSignal.any([signal, AbortSignal.timeout(ANSWER_TIMEOUT)])});
}
