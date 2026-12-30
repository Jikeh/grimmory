-- moon_started_file has the position files that Grimmory made, and now also the highlight files. md5 is the checksum of the position file as Grimmory made it, or as
-- it was before Grimmory wrote over it last, and next_md5 that of what it wrote then, also when Google's answer to that got lost. So the file is Grimmory's as long as
-- it has one of the two. Both are null when Grimmory didn't make the file, or Moon+ has written to it since. notes_md5 and next_notes_md5 are the same for the
-- highlight file. known_in_moon says that Moon+ has written a file under this name, so that the phone has the book under it. A row goes once Moon+ has written both
-- files, or the one that Grimmory made.
ALTER TABLE moon_started_file
    MODIFY COLUMN md5 VARCHAR(32) NULL,
    ADD COLUMN IF NOT EXISTS next_md5 VARCHAR(32) NULL,
    ADD COLUMN IF NOT EXISTS notes_md5 VARCHAR(32) NULL,
    ADD COLUMN IF NOT EXISTS next_notes_md5 VARCHAR(32) NULL,
    ADD COLUMN IF NOT EXISTS known_in_moon BOOLEAN NOT NULL DEFAULT FALSE;

-- Moon+ only takes highlights that are for a file of about the size of its own. file_size is how many bytes the book file had when Moon+ downloaded it: null for
-- downloads from before this, and when it couldn't be read. downloaded_at is when that was: null only for downloads from before this.
ALTER TABLE moon_download
    ADD COLUMN IF NOT EXISTS file_size BIGINT NULL,
    ADD COLUMN IF NOT EXISTS downloaded_at DATETIME(3) NULL;

-- The size that Moon+ gave itself in the last highlight file of its own that said one, and when it uploaded that. Of this and the download, the later one counts.
ALTER TABLE moon_book_match
    ADD COLUMN IF NOT EXISTS phone_size BIGINT NULL,
    ADD COLUMN IF NOT EXISTS phone_size_at DATETIME(3) NULL;
