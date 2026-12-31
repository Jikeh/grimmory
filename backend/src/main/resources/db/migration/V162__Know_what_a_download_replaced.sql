-- When Moon+ downloads a book, its files in Moon+'s folder get the name of the download. from_moon is set for a highlight file that Moon+ wrote and that Grimmory only
-- gave its name, and has written to since at most. Its highlights aren't Grimmory's own, but like one that Grimmory made it doesn't say that Moon+ has opened the
-- download, until Moon+ writes to it.
ALTER TABLE moon_made_file
    ADD COLUMN IF NOT EXISTS from_moon BOOLEAN NOT NULL DEFAULT FALSE;

-- What the phone calls the copy that the book was linked to before the download. The book goes back to that one when nobody opens the download, but by then neither its file
-- here nor its title need have anything to do with that name any more. Null when there was none, and for downloads from before this.
ALTER TABLE moon_download
    ADD COLUMN IF NOT EXISTS older_copy VARCHAR(500) CHARACTER SET utf8mb4 COLLATE utf8mb4_nopad_bin NULL;
