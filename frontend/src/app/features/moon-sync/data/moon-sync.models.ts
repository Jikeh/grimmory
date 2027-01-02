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
    /** Only does something with `startInMoon`. */
    readonly startOnDownloadOnly: boolean;
    readonly deviceId: MoonDeviceId;
  };
  readonly highlights: {
    readonly toGrimmory: boolean;
    readonly toMoon: boolean;
    /** Only does something with `toMoon`. */
    readonly pdfToMoon: boolean;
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
  /** How many linked books saving would have synced, some of them to Moon+: nothing was saved then. Null when there is nothing to confirm. */
  readonly booksToConfirm: number | null;
}

export interface MoonSettingsToSave {
  readonly settings: MoonSyncSettings;
  /** Save nothing yet when that sends to Moon+ for every linked book. */
  readonly askBeforeSending: boolean;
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

export type MoonLinkState = 'LINKED' | 'NOT_LINKED' | 'MOON_FILE_MISSING' | 'WAITING_FOR_DOWNLOAD' | 'NO_ACCESS' | 'FOLDER_UNAVAILABLE';
export type MoonUnmatchedReason = 'NO_CANDIDATE' | 'AMBIGUOUS' | 'OTHER_COPY' | 'LEFT_OVER' | 'NO_ACCESS' | 'BUSY';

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
  /** How many highlights of a PDF the phone only gets as they are here when Moon+ downloads it again. */
  readonly outdatedHighlights: number;
}

export type MoonSyncResult =
  | 'APPLIED'
  | 'ALREADY_THERE'
  | 'GRIMMORY_NEWER'
  | 'MOON_NEWER'
  | 'BACKWARDS'
  | 'APART'
  | 'STALE'
  | 'KEPT'
  | 'UNDONE'
  | 'OTHER_COPY'
  | 'UNRESOLVABLE'
  | 'NO_DEVICE_ID'
  | 'NO_MOON_FILE'
  | 'UNREADABLE'
  | 'FAILED';

/** What is wrong with sync, by what puts it right: the first two with every book, the others with one. */
export type MoonWarningKind =
  | 'FOLDER_UNAVAILABLE'
  | 'SYNC_ALL_FAILED'
  | 'PULL_FAILED'
  | 'POSITION_SKIPPED'
  | 'PUSH_FAILED'
  | 'PUSH_SKIPPED'
  | 'HIGHLIGHTS_FAILED'
  | 'HIGHLIGHTS_NOT_SENT'
  | 'HIGHLIGHTS_WAITING'
  | 'HIGHLIGHT_BLOCKED';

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
  /** It was one for every book so far. */
  readonly dryRun: boolean;
  /** Null when there was none since the server started. */
  readonly startedAt: string | null;
}

/** That a sync just failed which this user started. */
export interface MoonSyncFailure {
  /** Its title, or the name of its file. */
  readonly book: string;
  readonly kind: MoonSyncKind;
  readonly direction: 'TO_GRIMMORY' | 'TO_MOON';
  readonly result: MoonSyncResult;
  readonly problem: MoonStoreProblem | null;
  readonly moonFileName: string;
}

/** @property pullOnly takes over what is new in Moon+, but doesn't send Grimmory's position there */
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
  /** Whether the file's highlights are to be synced, either way. The reader doesn't wait for that. */
  readonly highlights: boolean;
}

/** The place that the reader is about to open, or where it is when it looks again: null for what isn't known. */
export interface MoonReaderOpening {
  readonly cfi: string | null;
  /** Of a PDF, counted from 1. */
  readonly page: number | null;
  readonly percentage: number | null;
}

/** Where the reader can go. */
export interface ReaderPlace {
  /** Null when only the percentage is known, or wanted, and in a PDF. */
  readonly cfi: string | null;
  /** The same in a PDF, counted from 1; null in other books. */
  readonly page: number | null;
  readonly percent: number;
}

/** Where Grimmory is, for a reader that is still at a place that someone went back from on the book's page. Nobody looked at Moon+ yet. */
export interface PlaceAfterUndo extends ReaderPlace {
  readonly undone: true;
  readonly ask: false;
}

/** Moon+'s position, as the reader learns of it when it opens a book, or looks again. */
export interface MoonReaderPlace extends ReaderPlace {
  readonly undone: false;
  /** Whether someone is to choose between it and Grimmory's; otherwise Grimmory took it over already. */
  readonly ask: boolean;
  /** As Moon+ counts it: chapter@split#offset, or the page of a PDF, counted from 0. */
  readonly moonPlace: string;
  readonly chapter: string | null;
  /** When Moon+ saved it. */
  readonly readAt: string;
  /** Why a sync leaves it alone, if it does. */
  readonly skipped: 'BACKWARDS' | 'APART' | 'STALE' | null;
  /** Of the place that the reader opens without it. */
  readonly grimmoryPercent: number;
  /** Whether Grimmory is at the reader's place when that is chosen, without the reader saving it once more. */
  readonly readerPlaceKept: boolean;
  /** Whether Grimmory's position replaces it when that is chosen. */
  readonly sentToMoon: boolean;
  /** The same once someone turned a page in the reader, which is saved then. */
  readonly pagesSentToMoon: boolean;
  /** The answer is only written down: nothing is changed. */
  readonly dryRun: boolean;
}

export type MoonSyncKind = 'PROGRESS' | 'HIGHLIGHTS' | 'LINK';

/** Why a highlight didn't come to the other side. TOO_LONG, SAME_PLACE and OLD_FORMAT are about Moon+'s highlights, OCCUPIED about Grimmory's. */
export type MoonHighlightProblem = 'OTHER_TEXT' | 'NO_PLACE' | 'AMBIGUOUS' | 'TOO_LONG' | 'SAME_PLACE' | 'OCCUPIED' | 'OLD_FORMAT';

/** What a sync did with a book's highlights, in one direction: how many of each, every one counted once. */
export interface MoonHighlightChanges {
  /** On the other side. */
  readonly added: number;
  /** The other side's are now as on this one. */
  readonly changed: number;
  /** The same, but someone had changed them on the other side, too, before that. */
  readonly replaced: number;
  /** On the other side, as they were on this one. */
  readonly deleted: number;
  /** Changed on both sides, and on the other one later. */
  readonly kept: number;
  /** Were on both sides before they were ever synced. */
  readonly paired: number;
  /** Didn't come to the other side. */
  readonly leftOut: number;
  /** The first of those, by the start of their texts. */
  readonly examples: readonly {readonly text: string; readonly problem: MoonHighlightProblem}[];
}

/** A book's highlights that sync deleted in the last 30 days, the last one first. */
export interface MoonDeletedHighlights {
  /** Whether they can be brought back now: not in a dry run. */
  readonly restorable: boolean;
  readonly highlights: readonly {
    readonly id: number;
    /** Where sync deleted it: in Moon+ when someone had deleted it here. */
    readonly direction: 'TO_GRIMMORY' | 'TO_MOON';
    readonly text: string;
    readonly color: string | null;
    readonly style: string | null;
    readonly note: string | null;
    readonly chapterTitle: string | null;
    /** When sync did. */
    readonly deletedAt: string;
    /** How long it can be brought back. */
    readonly keptUntil: string;
  }[];
}

export interface MoonHighlightRestoration {
  readonly bookId: number;
  /** The deleted highlight's. */
  readonly id: number;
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
  readonly kind: MoonSyncKind;
  readonly result: MoonSyncResult;
  readonly note: 'PERCENT_ONLY' | 'INEXACT' | null;
  /** What was wrong with Moon+'s folder. */
  readonly problem: MoonStoreProblem | null;
  readonly moonFileName: string;
  /** Moon+'s position as it counts it: chapter@split#offset, or the page of a PDF, counted from 0. */
  readonly moonPlace: string | null;
  /** Where Grimmory was before, as the book's page showed it, also when that was another of its files; or what was to be sent; null when it had no progress. */
  readonly grimmoryPercent: number | null;
  /** Where Moon+'s position is in Grimmory, whether it was applied or not; of one sent to Moon+ the percentage it says, of one undone where Grimmory went back to. */
  readonly incomingPercent: number | null;
  /** Null when it is about something else, or failed. */
  readonly highlights: MoonHighlightChanges | null;
  /** Only worked out: nothing was changed. */
  readonly dryRun: boolean;
}

export interface MoonSyncHistoryPage {
  readonly entries: readonly MoonSyncHistoryEntry[];
  /** What to ask the next page with, or null after the last. */
  readonly next: number | null;
}

/** Where in Moon+'s text of a book something is. */
export interface MoonPoint {
  readonly chapter: number;
  readonly split: number;
  readonly offset: number;
  /** False where that can be a few characters off. */
  readonly exact: boolean;
}

/** The text before a place and from there on. */
export interface MoonExcerpt {
  readonly before: string;
  readonly after: string;
}

/** Why there is no place in Grimmory for one of Moon+'s. */
export type MoonPlaceFailure = 'BOOK_UNSUPPORTED' | 'NO_CHAPTER' | 'NUMBER_UNCERTAIN' | 'OUTSIDE_BOOK' | 'CHAPTER_UNREADABLE' | 'NO_CHUNK' | 'NOT_IN_BOOK' | 'NO_CFI';

/** What each step from Moon+'s position to a place in Grimmory comes to. Those after one that leads nowhere are null. */
export interface MoonPlaceTrace {
  readonly chapter: {
    readonly title: string | null;
    /** What Moon+ put the chapter together from; none when it only shows the title. */
    readonly files: readonly {
      readonly index: number;
      /** Empty in a MOBI book. */
      readonly href: string;
      /** Where in the file's HTML the chapter's part of it starts. */
      readonly htmlFrom: number;
    }[];
    /** Into how many Moon+ splits it. */
    readonly chunks: number;
  } | null;
  readonly chunk: {
    readonly htmlStart: number;
    readonly htmlEnd: number;
    /** Of the text that Moon+ shows. */
    readonly renderedLength: number;
    /** Where that stops being certain. */
    readonly inexactFrom: number | null;
    readonly inexactReason: string | null;
    /** The position in the text as it is in the HTML. */
    readonly plainOffset: number;
    readonly text: MoonExcerpt;
  } | null;
  readonly section: {
    readonly index: number;
    readonly href: string;
    readonly offset: number;
    readonly exact: boolean;
    readonly text: MoonExcerpt;
  } | null;
  readonly place: {
    readonly cfi: string;
    readonly href: string;
    readonly exact: boolean;
  } | null;
  readonly failure: MoonPlaceFailure | null;
  /** More about it, only in English. */
  readonly detail: string | null;
}

/** One of Moon+'s files as it is on Google Drive. */
export interface MoonFileContent {
  readonly name: string;
  readonly modifiedAt: string;
  readonly md5: string;
  /** Null when it can't be unpacked. */
  readonly text: string | null;
  /** Why it can't be understood, only in English. */
  readonly error: string | null;
}

/** A place as Grimmory stores it. */
export interface MoonStoredPlace {
  /** A CFI, or a PDF's page. */
  readonly position: string | null;
  readonly href: string | null;
  readonly percent: number | null;
  readonly readAt: string | null;
}

/** Both sides of a linked book file as they are, and each step from Moon+'s position to the place in Grimmory. */
export interface MoonInspection {
  readonly bookFileId: number;
  readonly fileName: string;
  readonly type: 'EPUB' | 'MOBI' | 'AZW3' | 'PDF';
  readonly moonFileName: string;
  /** Why Moon+'s folder can't be read. */
  readonly problem: MoonStoreProblem | null;
  readonly positionFile: MoonFileContent | null;
  readonly notesFile: MoonFileContent | null;
  /** What the position file says: a chapter, split and offset, or a page. */
  readonly position: {
    readonly deviceId: string;
    readonly chapter: number | null;
    readonly split: number | null;
    readonly offset: number | null;
    /** Counted from 0. */
    readonly page: number | null;
    readonly percent: string;
    readonly webViewScrollOffset: string | null;
    /** Then the phone can be elsewhere. */
    readonly sentByGrimmory: boolean;
  } | null;
  readonly renderMode: {
    readonly trimBlankSpace: boolean;
    readonly indentParagraph: boolean;
    /** Whether one of the book's highlights confirmed it. */
    readonly calibrated: boolean;
  } | null;
  /** Why the book can't be read, only in English. */
  readonly bookError: string | null;
  readonly conversion: {
    /** Null for a PDF, and without the book. */
    readonly steps: MoonPlaceTrace | null;
    /** Of a PDF, counted from 1. */
    readonly page: number | null;
    /** What a sync takes for the place. */
    readonly percent: number;
  } | null;
  /** Whether progress is synced for the format, with the switches as they are. */
  readonly synced: boolean;
  /** A sync only writes down what it would do. */
  readonly dryRun: boolean;
  /** Whether a sync takes over exact places in this format, or only the percentage. */
  readonly exact: boolean;
  /** Both sides at the last sync; null when there was none. */
  readonly state: {
    /** Of the file that was looked at last. */
    readonly moonModifiedAt: string;
    readonly moonMd5: string;
    /** The last one taken for Moon+'s, which that file needn't have: an old one uploaded again isn't. */
    readonly moonPosition: string;
    /** Whether that leads to no exact place. */
    readonly positionUnresolvable: boolean;
    readonly grimmoryPosition: string | null;
    readonly grimmoryPercent: number | null;
    /** Whether both were at the same place then. */
    readonly inStep: boolean;
    /** Whether Grimmory's position is still to be sent, also without anyone reading on. */
    readonly overwriteMoon: boolean;
    /** Moon+'s place that was left alone and is still to be decided on. */
    readonly skippedPlace: string | null;
  } | null;
  /** Grimmory's place when the file was last only opened there. */
  readonly opened: {
    readonly position: string | null;
    readonly percent: number;
    /** Whether someone had read on to it before, and it is still to be sent. */
    readonly unsent: boolean;
  } | null;
  readonly grimmory: {
    /** Null when the file wasn't read. */
    readonly file: MoonStoredPlace | null;
    /** Where the reader opens any e-book file of the book. */
    readonly book: MoonStoredPlace | null;
    /** Null when the place in the file is no certain one. */
    readonly text: MoonExcerpt | null;
    readonly inMoon: MoonPoint | null;
    /** The same in a PDF, counted from 0. */
    readonly pageInMoon: number | null;
  };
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
  /** How many of Moon+'s files Grimmory can still make; null while it makes none, or when it isn't known. */
  readonly spareFiles: number | null;
}
