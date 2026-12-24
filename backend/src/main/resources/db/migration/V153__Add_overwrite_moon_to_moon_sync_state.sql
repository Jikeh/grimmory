-- Whether Grimmory's position is to go to Moon+ although nobody has read on in Grimmory since both sides were compared.
ALTER TABLE moon_sync_state
    ADD COLUMN IF NOT EXISTS overwrite_moon BOOLEAN NOT NULL DEFAULT FALSE;

-- Until now only the history told why Grimmory's position was kept. When it was the newer one, Moon+ is still to get it.
UPDATE moon_sync_state s
    JOIN moon_book_match m ON m.id = s.match_id
SET s.overwrite_moon = TRUE
WHERE s.in_step = FALSE
  AND (SELECT h.result
       FROM moon_sync_history h
       WHERE h.user_id = m.user_id
         AND h.book_file_id = m.book_file_id
         AND h.kind = 'PROGRESS'
         AND h.dry_run = FALSE
         AND h.result IN ('GRIMMORY_NEWER', 'BACKWARDS')
       ORDER BY h.id DESC
       LIMIT 1) = 'GRIMMORY_NEWER';
