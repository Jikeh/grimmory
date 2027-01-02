export const lookupQueryKeys = {
  all: () => ['lookup'] as const,
  define: (dictionaryId: string, word: string) => [...lookupQueryKeys.all(), 'define', dictionaryId, word] as const,
};
