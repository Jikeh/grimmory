-- moon_made_file, as moon_started_file is called now, has the position files that Grimmory made, and also the highlight files, each in a row of its own. So
-- moon_file_name is the name of the file itself now, and no longer that of the book. md5 is the checksum of the file as Grimmory made it, or as it was before
-- Grimmory wrote over it last, and next_md5 that of what it wrote then, also when Google's answer to that got lost. So the file is Grimmory's as long as it has
-- one of the two. The row goes once Moon+ has written to the file. known_in_moon says that Moon+ is known to have written either of the book's two files, now or
-- before, so that the phone has the book under this name.
-- book_id is the book that the highlights in the file were sent from, or came to since, also when the book file is in another one by now, or was linked anew. Null
-- when that were several, and for files from before this, which are all positions. The row outlives the book file, as the file in Moon+'s folder does: a book that comes
-- back as another one finds it there. The other constraints keep their old names.
ALTER TABLE IF EXISTS moon_started_file RENAME TO moon_made_file;

ALTER TABLE moon_made_file
    MODIFY COLUMN moon_file_name VARCHAR(503) CHARACTER SET utf8mb4 COLLATE utf8mb4_nopad_bin NOT NULL,
    MODIFY COLUMN book_file_id BIGINT NULL,
    ADD COLUMN IF NOT EXISTS book_id BIGINT NULL,
    ADD COLUMN IF NOT EXISTS next_md5 VARCHAR(32) NULL,
    ADD COLUMN IF NOT EXISTS known_in_moon BOOLEAN NOT NULL DEFAULT FALSE,
    DROP FOREIGN KEY IF EXISTS fk_moon_started_file_book_file,
    ADD CONSTRAINT fk_moon_made_file_book_file FOREIGN KEY IF NOT EXISTS (book_file_id) REFERENCES book_file (id) ON DELETE SET NULL;

UPDATE moon_made_file
SET moon_file_name = CONCAT(moon_file_name, '.po')
WHERE moon_file_name NOT LIKE '%.po'
  AND moon_file_name NOT LIKE '%.an';

-- Moon+ only takes highlights that are for a file of about the size of its own. file_size is how many bytes the book file had when Moon+ downloaded it: null for
-- downloads from before this, and when it couldn't be read. downloaded_at is when that was: null only for downloads from before this.
ALTER TABLE moon_download
    ADD COLUMN IF NOT EXISTS file_size BIGINT NULL,
    ADD COLUMN IF NOT EXISTS downloaded_at DATETIME(3) NULL;

-- The size that Moon+ gave itself in the last highlight file of its own that said one, and when it uploaded that. Or in one that an older version of Grimmory wrote to
-- since, which left the size as it was, and when that was. Of this and the download, the later one counts.
ALTER TABLE moon_book_match
    ADD COLUMN IF NOT EXISTS phone_size BIGINT NULL,
    ADD COLUMN IF NOT EXISTS phone_size_at DATETIME(3) NULL;
