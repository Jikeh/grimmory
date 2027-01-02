import {askProvider} from './lookup-request';
import type {Dictionary, DictionaryEntry} from './lookup.models';

/** What is used of an entry. */
interface FreeDictionaryEntry {
  word: string;
  phonetic?: string;
  /** Each can lack the text or the recording. One without a recording can also have an empty string for it. */
  phonetics: {text?: string; audio?: string}[];
  meanings: {partOfSpeech: string; definitions: {definition: string; example?: string}[]}[];
}

/** https://dictionaryapi.dev: English only, and without a key. */
export const FREE_DICTIONARY: Dictionary = {
  id: 'free-dictionary',
  name: 'Free Dictionary',
  async lookUp(word, signal) {
    const response = await askProvider(`https://api.dictionaryapi.dev/api/v2/entries/en/${encodeURIComponent(word)}`, signal);
    if (response.status === 404) return [];
    if (!response.ok) throw new Error(`Free Dictionary answered with ${response.status}`);
    // SAFETY: as its answers look like. Any other makes toEntry() throw, which counts as a failed lookup.
    const entries = await response.json() as FreeDictionaryEntry[];
    return entries.map(toEntry);
  },
};

function toEntry({word, phonetic, phonetics, meanings}: FreeDictionaryEntry): DictionaryEntry {
  return {
    word,
    phonetic: phonetic ?? phonetics.find(({text}) => text)?.text ?? null,
    audioUrl: phonetics.find(({audio}) => audio)?.audio ?? null,
    meanings: meanings.map(({partOfSpeech, definitions}) => ({
      partOfSpeech,
      senses: definitions.map(({definition, example}) => ({definition, example: example ?? null})),
    })),
  };
}
