-- The position in Moon+'s file that was left alone, as chapter@split#offset, until it is settled which side is to be kept.
ALTER TABLE moon_sync_state
    ADD COLUMN IF NOT EXISTS skipped_place VARCHAR(50) NULL;

-- For undoing it: when a position that was taken over was read, and the one before in the file, and the book's status before.
-- And how far the book was read where that was in another of its files.
ALTER TABLE moon_sync_history
    ADD COLUMN IF NOT EXISTS read_at DATETIME(3) NULL,
    ADD COLUMN IF NOT EXISTS read_before DATETIME(3) NULL,
    ADD COLUMN IF NOT EXISTS status_before VARCHAR(30) NULL,
    ADD COLUMN IF NOT EXISTS book_percent FLOAT NULL;

-- Grimmory's position was kept, but not because it was the newer one: Moon+'s was far behind it. A position looks like
-- 1738611943423*15@0#24956:33.8%.
UPDATE moon_sync_state
SET skipped_place = SUBSTRING_INDEX(SUBSTRING_INDEX(moon_position, '*', -1), ':', 1)
WHERE in_step = FALSE
  AND overwrite_moon = FALSE;
