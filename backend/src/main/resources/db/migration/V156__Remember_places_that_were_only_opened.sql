-- Grimmory's place in a linked book file when someone last opened it without reading on: syncing all books doesn't take it for
-- newer than Moon+'s. And whether it was read there before that and is still to be sent.
ALTER TABLE moon_book_match
    ADD COLUMN IF NOT EXISTS opened_position VARCHAR(1000) NULL,
    ADD COLUMN IF NOT EXISTS opened_percent FLOAT NULL,
    ADD COLUMN IF NOT EXISTS opened_unsent BOOLEAN NOT NULL DEFAULT FALSE;
