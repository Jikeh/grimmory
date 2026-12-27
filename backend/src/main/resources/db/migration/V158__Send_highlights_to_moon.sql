-- What Grimmory sent about a highlight that no file of Moon+'s own had yet (NEW or CHANGED), and the time that Moon+'s highlight had before.
ALTER TABLE moon_highlight
    ADD COLUMN IF NOT EXISTS sent VARCHAR(10) NULL,
    ADD COLUMN IF NOT EXISTS replaced_time BIGINT NULL;

-- Both sides when Grimmory's highlights were last sent: nothing is to be sent while they stay the same. And the file that Grimmory wrote
-- last, by its checksum, to tell it from Moon+'s own.
ALTER TABLE moon_book_match
    ADD COLUMN IF NOT EXISTS highlights_sent_hash CHAR(64) NULL,
    ADD COLUMN IF NOT EXISTS highlights_written_md5 VARCHAR(32) NULL;
