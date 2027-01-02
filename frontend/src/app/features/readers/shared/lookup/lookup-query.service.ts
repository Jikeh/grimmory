import {Service} from '@angular/core';
import {queryOptions} from '@tanstack/angular-query';

import {lookupQueryKeys} from './lookup-query-keys';
import {wordCandidates} from './lookup-text';
import type {Dictionary, DictionaryEntry} from './lookup.models';

/** An answer is kept for the session. A lookup that failed is only sent again when it is opened again, and fails at once without a network. */
const LOOKUP_DEFAULTS = {
  staleTime: Infinity,
  gcTime: Infinity,
  retry: false,
  refetchOnWindowFocus: false,
  refetchOnReconnect: false,
  networkMode: 'always',
} as const;

@Service()
export class LookupQueryService {
  define(dictionary: Dictionary, word: string) {
    return queryOptions({
      queryKey: lookupQueryKeys.define(dictionary.id, word),
      queryFn: async ({signal}): Promise<DictionaryEntry[]> => {
        for (const candidate of wordCandidates(word)) {
          const entries = await dictionary.lookUp(candidate, signal);
          if (entries.length > 0) return entries;
        }
        return [];
      },
      ...LOOKUP_DEFAULTS,
    });
  }
}
