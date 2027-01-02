export type LookupTab = 'define';

/** What a lookup can tell a provider about the book. */
export interface LookupBook {
  title: string;
  authors: readonly string[];
  /** As in the book's metadata: `Italian`, `ita`, `it-IT`. */
  language: string | null;
}

export interface DictionarySense {
  definition: string;
  example: string | null;
}

export interface DictionaryEntry {
  word: string;
  phonetic: string | null;
  audioUrl: string | null;
  meanings: {partOfSpeech: string; senses: DictionarySense[]}[];
}

export interface Dictionary {
  id: string;
  name: string;
  /** Without an entry for exactly this word, the answer is empty. */
  lookUp: (word: string, signal: AbortSignal) => Promise<DictionaryEntry[]>;
}
