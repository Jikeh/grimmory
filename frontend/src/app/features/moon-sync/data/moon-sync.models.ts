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
    readonly startInMoon: boolean;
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
  | 'NO_SPARE_FILES'
  /** Only in old entries of the history. */
  | 'NO_STORAGE'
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
export type MoonUnmatchedReason = 'NO_CANDIDATE' | 'AMBIGUOUS' | 'OTHER_COPY' | 'NO_ACCESS' | 'BUSY';

export interface MoonBookLink {
  readonly bookId: number;
  readonly bookTitle: string;
  readonly bookFileId: number;
  readonly fileName: string;
  readonly state: MoonLinkState;
  readonly moonFileName: string | null;
  readonly matchedAt: string | null;
  /** Whether there is something to sync for its format, with the switches as they are. */
  readonly synced: boolean;
}

export type MoonSyncResult =
  | 'APPLIED'
  | 'ALREADY_THERE'
  | 'GRIMMORY_NEWER'
  | 'BACKWARDS'
  | 'STALE'
  | 'KEPT'
  | 'UNDONE'
  | 'OTHER_COPY'
  | 'UNRESOLVABLE'
  | 'NO_DEVICE_ID'
  | 'UNREADABLE'
  | 'FAILED';

/** What is wrong with sync, by what puts it right: the first two with every book, the others with one. */
export type MoonWarningKind =
  | 'FOLDER_UNAVAILABLE'
  | 'SYNC_ALL_FAILED'
  | 'PULL_FAILED'
  | 'POSITION_SKIPPED'
  | 'PUSH_FAILED'
  | 'PUSH_SKIPPED';

/** Something that is wrong with sync right now. What says which book it is about is null when that is every book. */
export interface MoonSyncWarning {
  readonly id: number;
  readonly kind: MoonWarningKind;
  readonly bookId: number | null;
  readonly bookTitle: string | null;
  readonly bookFileId: number | null;
  readonly fileName: string | null;
  readonly moonFileName: string | null;
  /** What came of the book's sync. */
  readonly result: MoonSyncResult | null;
  /** What is wrong with Moon+'s folder. */
  readonly problem: MoonStoreProblem | null;
  /** Since when. */
  readonly createdAt: string;
}

/** Newest first. */
export interface MoonSyncWarnings {
  /** About every book. */
  readonly general: readonly MoonSyncWarning[];
  /** About one book file each. */
  readonly books: readonly MoonSyncWarning[];
}

/** How far syncing every linked book is, or how it ended. */
export interface MoonSyncAllRun {
  readonly running: boolean;
  /** Books that were looked at; fewer than the total when it ended early. */
  readonly done: number;
  /** 0 until new books are linked. */
  readonly total: number;
  readonly failed: number;
  /** Why Moon+'s folder couldn't be used, which ended it. */
  readonly problem: MoonStoreProblem | null;
  /** Something went wrong in Grimmory, which the server's log has. */
  readonly unexpected: boolean;
  /** Null when there was none since the server started. */
  readonly startedAt: string | null;
}

/** That a sync just failed which this user started. */
export interface MoonSyncFailure {
  readonly bookId: number;
  /** Its title, or the name of its file. */
  readonly book: string;
  readonly direction: 'TO_GRIMMORY' | 'TO_MOON';
  readonly result: MoonSyncResult;
  readonly problem: MoonStoreProblem | null;
  readonly moonFileName: string;
}

/** @property pullOnly takes over what is new in Moon+, but sends nothing there */
export interface MoonBookSync {
  readonly bookId: number;
  readonly pullOnly: boolean;
}

/** What someone can decide about a book's sync, by the entry of the history that says what was done. */
export interface MoonSyncChoices {
  /** Moon+'s positions that were left alone, until someone chooses a side or reads on. */
  readonly skipped: readonly MoonSyncHistoryEntry[];
  /** The last positions taken over from Moon+ that weren't undone. */
  readonly undoable: readonly MoonSyncHistoryEntry[];
}

export interface MoonSyncDecision {
  readonly bookId: number;
  readonly entryId: number;
  readonly choice: 'use-moon' | 'keep-grimmory' | 'undo';
}

export interface MoonReaderFile {
  readonly bookId: number;
  readonly bookFileId: number;
}

export interface MoonReaderSync {
  /** Whether Moon+ is to be asked for its position before the reader opens the file. */
  readonly synced: boolean;
  readonly waitSeconds: number;
}

/** The place that the reader is about to open: null for what isn't known. */
export interface MoonReaderOpening {
  readonly cfi: string | null;
  readonly percentage: number | null;
}

/** Where the reader can go. */
export interface ReaderPlace {
  /** Null when only the percentage is known, or wanted. */
  readonly cfi: string | null;
  readonly percent: number;
}

/** Moon+'s position, as the reader learns of it when it opens a book. */
export interface MoonReaderPlace extends ReaderPlace {
  /** Whether someone is to choose between it and Grimmory's; otherwise Grimmory took it over already. */
  readonly ask: boolean;
  /** As Moon+ counts it: chapter@split#offset. */
  readonly moonPlace: string;
  readonly chapter: string | null;
  /** When Moon+ saved it. */
  readonly readAt: string;
  /** Why a sync leaves it alone, if it does. */
  readonly skipped: 'BACKWARDS' | 'STALE' | null;
  /** Of the place that the reader opens without it. */
  readonly grimmoryPercent: number;
  /** Whether Grimmory's position replaces it when that is chosen. */
  readonly sentToMoon: boolean;
  /** The same once someone turned a page in the reader, which is saved then. */
  readonly pagesSentToMoon: boolean;
  /** The answer is only written down: nothing is changed. */
  readonly dryRun: boolean;
}

/** One thing sync did with a book file, or decided not to do. */
export interface MoonSyncHistoryEntry {
  readonly id: number;
  readonly createdAt: string;
  readonly bookId: number;
  readonly bookTitle: string | null;
  readonly bookFileId: number;
  readonly fileName: string;
  readonly direction: 'TO_GRIMMORY' | 'TO_MOON';
  readonly kind: 'PROGRESS' | 'LINK';
  readonly result: MoonSyncResult;
  readonly note: 'PERCENT_ONLY' | 'INEXACT' | null;
  /** What was wrong with Moon+'s folder. */
  readonly problem: MoonStoreProblem | null;
  readonly moonFileName: string;
  /** Moon+'s position as it counts it: chapter@split#offset. */
  readonly moonPlace: string | null;
  /** Where Grimmory was before, as the book's page showed it, also when that was another of its files; or what was to be sent; null when it had no progress. */
  readonly grimmoryPercent: number | null;
  /** Where Moon+'s position is in Grimmory, whether it was applied or not; of one sent to Moon+ the percentage it says, of one undone where Grimmory went back to. */
  readonly incomingPercent: number | null;
  /** Only worked out: nothing was changed. */
  readonly dryRun: boolean;
}

export interface MoonSyncHistoryPage {
  readonly entries: readonly MoonSyncHistoryEntry[];
  /** What to ask the next page with, or null after the last. */
  readonly next: number | null;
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
  /** How many books can still be started in Moon+; null while that is off, or when it isn't known. */
  readonly spareFiles: number | null;
}
