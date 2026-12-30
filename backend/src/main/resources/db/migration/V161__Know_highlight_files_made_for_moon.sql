-- moon_started_file has the position files that Grimmory made, and now also the highlight files. notes_md5 is the checksum of the highlight file that Grimmory
-- wrote last, or set out to make, and next_notes_md5 that of the one that it is about to write over it, as Google's answer to that can get lost. Both are null when
-- Grimmory didn't make the highlight file, or Moon+ has written to it since. md5, of the position, is null when Grimmory made only the highlight file. Once Moon+
-- has written a position, the whole row goes.
ALTER TABLE moon_started_file
    MODIFY COLUMN md5 VARCHAR(32) NULL,
    ADD COLUMN IF NOT EXISTS notes_md5 VARCHAR(32) NULL,
    ADD COLUMN IF NOT EXISTS next_notes_md5 VARCHAR(32) NULL;

-- How many bytes the book file had when Moon+ downloaded it, and when that was: Moon+ only takes highlights that are for a file of about the size of its own.
-- Null for downloads from before this, and once Moon+ has uploaded highlights itself, which say the size.
ALTER TABLE moon_download
    ADD COLUMN IF NOT EXISTS file_size BIGINT NULL,
    ADD COLUMN IF NOT EXISTS downloaded_at DATETIME(3) NULL;
