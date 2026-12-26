-- Grimmory's place in a linked book file when someone last opened it without reading on. Syncing all books doesn't send that.
ALTER TABLE moon_book_match
    ADD COLUMN IF NOT EXISTS opened_position VARCHAR(1000) NULL,
    ADD COLUMN IF NOT EXISTS opened_percent FLOAT NULL;
