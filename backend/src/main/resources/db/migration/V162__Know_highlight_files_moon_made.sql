-- When Moon+ downloads a book, its files in Moon+'s folder get the name of the download. from_moon is set for a highlight file that Moon+ wrote and that Grimmory only
-- gave its name, and has written to since at most. Its highlights aren't Grimmory's own, but like one that Grimmory made it doesn't say that Moon+ has opened the
-- download, until Moon+ writes to it.
ALTER TABLE moon_made_file
    ADD COLUMN IF NOT EXISTS from_moon BOOLEAN NOT NULL DEFAULT FALSE;
