-- Whether Moon+'s file holds a position that was left alone, and nobody has said yet which one is to be kept.
ALTER TABLE moon_sync_state
    ADD COLUMN IF NOT EXISTS skipped BOOLEAN NOT NULL DEFAULT FALSE;

-- Grimmory's position was kept, but not because it was the newer one: Moon+'s was far behind it.
UPDATE moon_sync_state
SET skipped = TRUE
WHERE in_step = FALSE
  AND overwrite_moon = FALSE;
