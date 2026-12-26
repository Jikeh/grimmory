-- What is wrong with Moon+ sync: with every book, or with a linked one, whose link takes it along. Open until it is cleared.
CREATE TABLE IF NOT EXISTS moon_sync_warning
(
    id         BIGINT AUTO_INCREMENT NOT NULL,
    user_id    BIGINT                NOT NULL,
    match_id   BIGINT                NULL,
    kind       VARCHAR(30)           NOT NULL,
    result     VARCHAR(30)           NULL,
    problem    VARCHAR(30)           NULL,
    created_at DATETIME(3)           NOT NULL,
    cleared_at DATETIME(3)           NULL,
    CONSTRAINT pk_moon_sync_warning PRIMARY KEY (id),
    CONSTRAINT fk_moon_sync_warning_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT fk_moon_sync_warning_match FOREIGN KEY (match_id) REFERENCES moon_book_match (id) ON DELETE CASCADE,
    INDEX idx_moon_sync_warning_open (user_id, cleared_at),
    INDEX idx_moon_sync_warning_cleared (cleared_at)
);

-- Positions that were left alone until now, and that nobody has decided about.
INSERT INTO moon_sync_warning (user_id, match_id, kind, result, created_at)
SELECT m.user_id, m.id, 'POSITION_SKIPPED', h.result, h.created_at
FROM moon_sync_state s
         JOIN moon_book_match m ON m.id = s.match_id
         JOIN moon_sync_history h ON h.id = (SELECT MAX(l.id)
                                             FROM moon_sync_history l
                                             WHERE l.user_id = m.user_id
                                               AND l.book_file_id = m.book_file_id
                                               AND l.created_at >= m.matched_at
                                               AND l.kind = 'PROGRESS'
                                               AND l.direction = 'TO_GRIMMORY'
                                               AND l.dry_run = FALSE
                                               AND l.result IN ('BACKWARDS', 'STALE')
                                               AND l.moon_place = s.skipped_place)
WHERE NOT EXISTS (SELECT 1 FROM moon_sync_warning w WHERE w.match_id = m.id AND w.kind = 'POSITION_SKIPPED' AND w.cleared_at IS NULL);
