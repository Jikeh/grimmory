-- Grimmory can make Moon+'s highlight file, too, with or without the position file. The same for that: the checksum of what Grimmory wrote last.
-- Each is null when Grimmory didn't make that file, or Moon+ has written to it since.
ALTER TABLE moon_started_file
    MODIFY COLUMN md5 VARCHAR(32) NULL,
    ADD COLUMN IF NOT EXISTS notes_md5 VARCHAR(32) NULL;
