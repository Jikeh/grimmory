-- What Moon+ called a book file that a user's Moon+ downloaded from the OPDS catalog, by title and authors at that time. Of a long name only
-- the beginning.
CREATE TABLE IF NOT EXISTS moon_download
(
    id             BIGINT AUTO_INCREMENT                                       NOT NULL,
    user_id        BIGINT                                                      NOT NULL,
    book_file_id   BIGINT                                                      NOT NULL,
    moon_file_name VARCHAR(500) CHARACTER SET utf8mb4 COLLATE utf8mb4_nopad_bin NOT NULL,
    CONSTRAINT pk_moon_download PRIMARY KEY (id),
    CONSTRAINT uk_moon_download_file UNIQUE (user_id, book_file_id),
    CONSTRAINT fk_moon_download_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT fk_moon_download_book_file FOREIGN KEY (book_file_id) REFERENCES book_file (id) ON DELETE CASCADE
);

-- The position files that Grimmory made to start a book in Moon+, by the name of the book's file, with the checksum of what it wrote last. As
-- long as that is still in the file, the phone hasn't opened a book of this name.
CREATE TABLE IF NOT EXISTS moon_started_file
(
    id             BIGINT AUTO_INCREMENT                                       NOT NULL,
    user_id        BIGINT                                                      NOT NULL,
    book_file_id   BIGINT                                                      NOT NULL,
    moon_file_name VARCHAR(500) CHARACTER SET utf8mb4 COLLATE utf8mb4_nopad_bin NOT NULL,
    md5            VARCHAR(32)                                                 NOT NULL,
    CONSTRAINT pk_moon_started_file PRIMARY KEY (id),
    CONSTRAINT uk_moon_started_file_name UNIQUE (user_id, moon_file_name),
    CONSTRAINT fk_moon_started_file_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT fk_moon_started_file_book_file FOREIGN KEY (book_file_id) REFERENCES book_file (id) ON DELETE CASCADE
);

-- Those made until now, as far as it can be told: Grimmory sent a position to a linked book without ever having taken up or decided about
-- one of Moon+'s. Moon+ can have written the same place again since, which left no trace; its next change corrects that.
INSERT IGNORE INTO moon_started_file (user_id, book_file_id, moon_file_name, md5)
SELECT m.user_id, m.book_file_id, m.moon_file_name, s.moon_md5
FROM moon_book_match m
         JOIN moon_sync_state s ON s.match_id = m.id
WHERE EXISTS (SELECT 1
              FROM moon_sync_history h
              WHERE h.user_id = m.user_id
                AND h.book_file_id = m.book_file_id
                AND h.created_at >= m.matched_at
                AND h.kind = 'PROGRESS'
                AND h.direction = 'TO_MOON'
                AND h.result = 'APPLIED'
                AND h.dry_run = FALSE)
  AND NOT EXISTS (SELECT 1
                  FROM moon_sync_history h
                  WHERE h.user_id = m.user_id
                    AND h.book_file_id = m.book_file_id
                    AND h.created_at >= m.matched_at
                    AND h.kind = 'PROGRESS'
                    AND h.direction = 'TO_GRIMMORY'
                    AND h.result NOT IN ('FAILED', 'UNREADABLE'));

-- Whether Grimmory's place waited in a file that it had made under another name, so that Moon+ opened the book without knowing it. Until the place is
-- there, or both sides agree.
ALTER TABLE moon_book_match
    ADD COLUMN IF NOT EXISTS place_unknown BOOLEAN NOT NULL DEFAULT FALSE;

-- How the name on the phone is the book file's: EXACT, DOWNLOAD (the name of a download from the OPDS catalog) or NUMBER_IGNORED.
ALTER TABLE moon_book_match
    ADD COLUMN IF NOT EXISTS matched_by VARCHAR(20) NOT NULL DEFAULT 'EXACT';
UPDATE moon_book_match
SET matched_by = 'NUMBER_IGNORED'
WHERE number_ignored = TRUE;
ALTER TABLE moon_book_match
    DROP COLUMN IF EXISTS number_ignored;
