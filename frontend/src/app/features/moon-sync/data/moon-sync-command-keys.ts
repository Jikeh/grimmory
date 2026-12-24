export const moonSyncCommandKeys = {
  all: () => ['moon-sync', 'command'] as const,
  saveSettings: () => [...moonSyncCommandKeys.all(), 'save-settings'] as const,
  testConnection: () => [...moonSyncCommandKeys.all(), 'test-connection'] as const,
  syncBook: () => [...moonSyncCommandKeys.all(), 'sync-book'] as const,
};

export const moonSyncCommandScopes = {
  settings: {id: 'moon-sync.command.settings'} as const,
};
