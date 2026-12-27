-- Which highlight in Moon+ is which in Grimmory, for a linked book file. It goes with either: with the link, and with Grimmory's highlight.
CREATE TABLE IF NOT EXISTS moon_highlight
(
    id            BIGINT AUTO_INCREMENT NOT NULL,
    match_id      BIGINT                NOT NULL,
    annotation_id BIGINT                NOT NULL,
    chapter       INT                   NOT NULL,
    split         INT                   NOT NULL,
    position      BIGINT                NOT NULL,
    text_hash     CHAR(64)              NOT NULL,
    look_hash     CHAR(64)              NOT NULL,
    note_hash     CHAR(64)              NOT NULL,
    CONSTRAINT pk_moon_highlight PRIMARY KEY (id),
    CONSTRAINT uk_moon_highlight_moon UNIQUE (match_id, chapter, split, position, text_hash),
    CONSTRAINT uk_moon_highlight_annotation UNIQUE (match_id, annotation_id),
    CONSTRAINT fk_moon_highlight_match FOREIGN KEY (match_id) REFERENCES moon_book_match (id) ON DELETE CASCADE,
    CONSTRAINT fk_moon_highlight_annotation FOREIGN KEY (annotation_id) REFERENCES annotations (id) ON DELETE CASCADE
);

-- The highlight file of a linked book that Grimmory looked at last, by its checksum: nothing is new while it stays the same. And
-- which book the highlights went to, as the file can be moved to another one, where they are missing then.
ALTER TABLE moon_book_match
    ADD COLUMN IF NOT EXISTS highlights_md5 VARCHAR(32) NULL,
    ADD COLUMN IF NOT EXISTS highlights_book_id BIGINT NULL;

-- What a sync did with highlights: how many, and which ones it left out.
ALTER TABLE moon_sync_history
    ADD COLUMN IF NOT EXISTS highlights JSON NULL;
