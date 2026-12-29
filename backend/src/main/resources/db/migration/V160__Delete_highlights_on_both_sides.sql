-- Highlights that were deleted on one side, and so are to go from the other one, too, or went from it. What Grimmory had, to bring it back within
-- 30 days, and what Moon+ calls it: the phone can upload an old copy of one deleted here until it has seen that.
CREATE TABLE IF NOT EXISTS moon_deleted_highlight
(
    id            BIGINT AUTO_INCREMENT NOT NULL,
    user_id       BIGINT                NOT NULL,
    book_id       BIGINT                NOT NULL,
    match_id      BIGINT                NULL,
    direction     VARCHAR(20)           NOT NULL,
    deleted_at    DATETIME(3)           NOT NULL,
    synced_at     DATETIME(3)           NULL,
    awaits_phone  BOOLEAN               NOT NULL,
    chapter       INT                   NOT NULL,
    split         INT                   NOT NULL,
    position      BIGINT                NOT NULL,
    text_hash     CHAR(64)              NOT NULL,
    made_here     BOOLEAN               NOT NULL,
    cfi           VARCHAR(1000)         NOT NULL,
    text          VARCHAR(5000)         NOT NULL,
    color         VARCHAR(20)           NULL,
    style         VARCHAR(50)           NULL,
    note          VARCHAR(5000)         NULL,
    chapter_title VARCHAR(500)          NULL,
    CONSTRAINT pk_moon_deleted_highlight PRIMARY KEY (id),
    CONSTRAINT fk_moon_deleted_highlight_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT fk_moon_deleted_highlight_book FOREIGN KEY (book_id) REFERENCES book (id) ON DELETE CASCADE,
    CONSTRAINT fk_moon_deleted_highlight_match FOREIGN KEY (match_id) REFERENCES moon_book_match (id) ON DELETE SET NULL,
    INDEX idx_moon_deleted_highlight_book (user_id, book_id)
);

-- Set for a highlight that the phone may lose without anyone deleting it, because its file had something else at the same place. Moon+'s record of a
-- deleted highlight there is of this one from that time on.
ALTER TABLE moon_highlight
    ADD COLUMN IF NOT EXISTS at_risk_time BIGINT NULL;

-- Where the notes in Moon+'s highlight file started when it was last looked at. A file that has none of them any more is from a phone that lost its
-- notes, and says nothing about what was deleted. Null for files from before this. And whether what was deleted in Moon+ was deleted here, too, when
-- its highlights last came to Grimmory.
-- And the file that Grimmory set out to write last, by its checksum: when Google's answer to that is lost, it mustn't be taken for Moon+'s own, or
-- what the phone never got would count as deleted there.
ALTER TABLE moon_book_match
    ADD COLUMN IF NOT EXISTS highlights_places MEDIUMTEXT NULL,
    ADD COLUMN IF NOT EXISTS highlights_deletions_seen BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS highlights_writing_md5 VARCHAR(32) NULL;
