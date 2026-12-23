export interface MoonConnection {
  readonly enabled: boolean;
  readonly linkedUserId: number | null;
  readonly driveFolderId: string | null;
  readonly serviceAccountFile: string | null;
}

export interface MoonFormats {
  readonly epub: boolean;
  readonly mobi: boolean;
  readonly pdf: boolean;
}

export type MoonDeviceId = 'GRIMMORY' | 'BORROWED';

export interface MoonSyncSettings {
  readonly connection: MoonConnection;
  readonly progress: {
    readonly enabled: boolean;
    readonly exactToGrimmory: MoonFormats;
    readonly exactToMoon: MoonFormats;
    readonly deviceId: MoonDeviceId;
  };
  readonly highlights: {
    readonly toGrimmory: boolean;
    readonly toMoon: boolean;
    readonly deleteInGrimmory: boolean;
    readonly deleteInMoon: boolean;
    readonly createMoonFiles: boolean;
  };
  readonly running: {
    readonly dryRun: boolean;
    readonly sweepEnabled: boolean;
    readonly sweepIntervalMinutes: number;
    readonly pullWaitSeconds: number;
  };
}

export interface MoonSyncSettingsResponse {
  readonly settings: MoonSyncSettings;
  /** The key file the server's environment names, used while the settings have none. */
  readonly defaultServiceAccountFile: string | null;
}

/** Why Moon+'s folder can't be used. */
export type MoonStoreProblem =
  | 'CREDENTIALS_NOT_SET'
  | 'CREDENTIALS_NOT_FOUND'
  | 'CREDENTIALS_INVALID'
  | 'CREDENTIALS_REJECTED'
  | 'FOLDER_NOT_SET'
  | 'FOLDER_NOT_SHARED'
  | 'NOT_A_FOLDER'
  | 'READ_ONLY'
  | 'DRIVE_API_DISABLED'
  | 'RATE_LIMITED'
  | 'UNREACHABLE'
  | 'UNEXPECTED';

export interface MoonConnectionTestResult {
  /** Whom the folder must be shared with; null when the credentials are the problem. */
  readonly account: string | null;
  readonly folder: {
    readonly folderName: string;
    readonly writable: boolean;
    readonly positionFiles: number;
    readonly notesFiles: number;
  } | null;
  readonly problem: MoonStoreProblem | null;
}

export type MoonLinkState = 'LINKED' | 'NOT_LINKED' | 'MOON_FILE_MISSING' | 'NO_ACCESS' | 'FOLDER_UNAVAILABLE';
export type MoonMatchStrategy = 'ISBN' | 'FILE_NAME' | 'TITLE_AUTHOR' | 'FUZZY_TITLE_AUTHOR';
export type MoonUnmatchedReason = 'NO_CANDIDATE' | 'AMBIGUOUS' | 'OLDER_COPY' | 'ALREADY_LINKED' | 'NO_ACCESS' | 'BUSY';

export interface MoonBookLink {
  readonly bookId: number;
  readonly bookTitle: string;
  readonly bookFileId: number;
  readonly fileName: string;
  readonly state: MoonLinkState;
  readonly moonFileName: string | null;
  readonly strategy: MoonMatchStrategy | null;
  readonly confidence: number | null;
  readonly matchedAt: string | null;
}

export interface MoonLinkOverview {
  readonly linked: readonly MoonBookLink[];
  readonly unlinked: readonly {
    readonly moonFileName: string;
    /** Null when the last run didn't get to it, or there was none since the server started. */
    readonly reason: MoonUnmatchedReason | null;
  }[];
  readonly problem: MoonStoreProblem | null;
  /** Books are being linked right now, and the rest is empty until that is done. */
  readonly linking: boolean;
}
