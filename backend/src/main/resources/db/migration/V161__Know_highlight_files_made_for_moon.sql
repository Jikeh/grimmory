-- Grimmory can make Moon+'s highlight file, too, with or without the position file. The same for that: the checksum of what Grimmory wrote last.
-- Null when Grimmory didn't make the highlight file, or Moon+ has written to it since. The position's is null when Grimmory made only the other one;
-- once Moon+ has written a position, the whole row goes.
ALTER TABLE moon_started_file
    MODIFY COLUMN md5 VARCHAR(32) NULL,
    ADD COLUMN IF NOT EXISTS notes_md5 VARCHAR(32) NULL;
