-- What Moon+'s and Grimmory's positions in a linked book file were when they were last compared. It goes with the link.
CREATE TABLE IF NOT EXISTS moon_sync_state
(
    match_id              BIGINT        NOT NULL,
    moon_modified_at      DATETIME(3)   NOT NULL,
    moon_md5              VARCHAR(32)   NOT NULL,
    moon_position         VARCHAR(255)  NOT NULL,
    position_unresolvable BOOLEAN       NOT NULL,
    in_step               BOOLEAN       NOT NULL,
    grimmory_position     VARCHAR(1000) NULL,
    grimmory_percent      FLOAT         NULL,
    CONSTRAINT pk_moon_sync_state PRIMARY KEY (match_id),
    CONSTRAINT fk_moon_sync_state_match FOREIGN KEY (match_id) REFERENCES moon_book_match (id) ON DELETE CASCADE
);

-- What Moon+ sync did or decided not to do, kept for 90 days.
CREATE TABLE IF NOT EXISTS moon_sync_history
(
    id                BIGINT AUTO_INCREMENT                                        NOT NULL,
    user_id           BIGINT                                                       NOT NULL,
    book_file_id      BIGINT                                                       NOT NULL,
    created_at        DATETIME(3)                                                  NOT NULL,
    direction         VARCHAR(20)                                                  NOT NULL,
    kind              VARCHAR(20)                                                  NOT NULL,
    result            VARCHAR(30)                                                  NOT NULL,
    note              VARCHAR(30)                                                  NULL,
    problem           VARCHAR(30)                                                  NULL,
    moon_file_name    VARCHAR(500) CHARACTER SET utf8mb4 COLLATE utf8mb4_nopad_bin NOT NULL,
    moon_place        VARCHAR(50)                                                  NULL,
    grimmory_position VARCHAR(1000)                                                NULL,
    grimmory_percent  FLOAT                                                        NULL,
    incoming_position VARCHAR(1000)                                                NULL,
    incoming_percent  FLOAT                                                        NULL,
    dry_run           BOOLEAN                                                      NOT NULL,
    CONSTRAINT pk_moon_sync_history PRIMARY KEY (id),
    CONSTRAINT fk_moon_sync_history_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT fk_moon_sync_history_book_file FOREIGN KEY (book_file_id) REFERENCES book_file (id) ON DELETE CASCADE,
    INDEX idx_moon_sync_history_file (user_id, book_file_id, id),
    INDEX idx_moon_sync_history_created (created_at)
);
