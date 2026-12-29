export const moonSyncCommandKeys = {
  all: () => ['moon-sync', 'command'] as const,
  saveSettings: () => [...moonSyncCommandKeys.all(), 'save-settings'] as const,
  testConnection: () => [...moonSyncCommandKeys.all(), 'test-connection'] as const,
  syncAll: () => [...moonSyncCommandKeys.all(), 'sync-all'] as const,
  syncBook: () => [...moonSyncCommandKeys.all(), 'sync-book'] as const,
  decide: () => [...moonSyncCommandKeys.all(), 'decide'] as const,
  restoreHighlight: () => [...moonSyncCommandKeys.all(), 'restore-highlight'] as const,
  openReader: () => [...moonSyncCommandKeys.all(), 'open-reader'] as const,
  syncHighlights: () => [...moonSyncCommandKeys.all(), 'sync-highlights'] as const,
  jump: () => [...moonSyncCommandKeys.all(), 'jump'] as const,
  stay: () => [...moonSyncCommandKeys.all(), 'stay'] as const,
};

export const moonSyncCommandScopes = {
  settings: {id: 'moon-sync.command.settings'} as const,
};
