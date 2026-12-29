export const moonSyncQueryKeys = {
  all: () => ['moon-sync', 'query'] as const,
  settings: () => [...moonSyncQueryKeys.all(), 'settings'] as const,
  users: () => [...moonSyncQueryKeys.all(), 'users'] as const,
  links: () => [...moonSyncQueryKeys.all(), 'links'] as const,
  overview: () => [...moonSyncQueryKeys.links(), 'overview'] as const,
  bookLinks: (bookId: number) => [...moonSyncQueryKeys.links(), 'book', bookId] as const,
  reader: (bookId: number, bookFileId: number) => [...moonSyncQueryKeys.links(), 'reader', bookId, bookFileId] as const,
  inspection: (bookId: number) => [...moonSyncQueryKeys.all(), 'inspection', bookId] as const,
  warnings: () => [...moonSyncQueryKeys.all(), 'warnings'] as const,
  syncAll: () => [...moonSyncQueryKeys.all(), 'sync-all'] as const,
  histories: () => [...moonSyncQueryKeys.all(), 'history'] as const,
  /** Of one book, or of all. */
  history: (bookId: number | null) => [...moonSyncQueryKeys.histories(), {bookId}] as const,
  /** Among the histories, as every sync that adds to those can change them. */
  choices: (bookId: number) => [...moonSyncQueryKeys.histories(), 'choices', bookId] as const,
  /** Among those, as one that is brought back needn't add to the histories. */
  deletedHighlights: (bookId: number) => [...moonSyncQueryKeys.choices(bookId), 'deleted-highlights'] as const,
};
