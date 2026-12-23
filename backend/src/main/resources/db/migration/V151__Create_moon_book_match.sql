-- Which of Moon+ Reader's books is which book file, for the user Moon+ sync is linked to.
-- Names are compared exactly: Drive can hold names that differ only by case, accents or a trailing space.
CREATE TABLE IF NOT EXISTS moon_book_match
(
    id             BIGINT AUTO_INCREMENT                                       NOT NULL,
    user_id        BIGINT                                                      NOT NULL,
    book_file_id   BIGINT                                                      NOT NULL,
    moon_file_name VARCHAR(500) CHARACTER SET utf8mb4 COLLATE utf8mb4_nopad_bin NOT NULL,
    strategy       VARCHAR(32)                                                 NOT NULL,
    confidence     DOUBLE                                                      NOT NULL,
    matched_at     DATETIME(3)                                                 NOT NULL,
    content_hash   VARCHAR(128)                                                NULL,
    CONSTRAINT pk_moon_book_match PRIMARY KEY (id),
    CONSTRAINT uk_moon_book_match_file UNIQUE (user_id, book_file_id),
    CONSTRAINT uk_moon_book_match_name UNIQUE (user_id, moon_file_name),
    CONSTRAINT fk_moon_book_match_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT fk_moon_book_match_book_file FOREIGN KEY (book_file_id) REFERENCES book_file (id) ON DELETE CASCADE
);
