-- Which highlight of a PDF in Grimmory is which one of Moon+'s. The PDF reader's annotations are one JSON text for each book, so the ID is the one in there.
-- A row stays when the highlight is deleted in Grimmory: Moon+ takes no deletions for PDFs, and goes on sending it.
-- Those that can't be in Moon+'s file have -1 for first_char and last_char: the phone only gets them with the PDF.
CREATE TABLE IF NOT EXISTS moon_pdf_highlight
(
    id            BIGINT AUTO_INCREMENT NOT NULL,
    match_id      BIGINT                NOT NULL,
    book_id       BIGINT                NOT NULL,
    annotation_id VARCHAR(64)           NOT NULL,
    page          INT                   NOT NULL,
    first_char    INT                   NOT NULL,
    last_char     INT                   NOT NULL,
    text_hash     CHAR(64)              NOT NULL,
    -- What Moon+ said last.
    look_hash     CHAR(64)              NOT NULL,
    note_hash     CHAR(64)              NOT NULL,
    -- What the PDF on the phone has, as far as Grimmory knows.
    phone_look    CHAR(64)              NOT NULL,
    phone_note    CHAR(64)              NOT NULL,
    phone_gone    BOOLEAN               NOT NULL DEFAULT FALSE,
    -- Sent, and not yet seen in a file that Moon+ wrote.
    unconfirmed   BOOLEAN               NOT NULL DEFAULT FALSE,
    CONSTRAINT pk_moon_pdf_highlight PRIMARY KEY (id),
    CONSTRAINT uk_moon_pdf_highlight_moon UNIQUE (match_id, page, first_char, text_hash),
    CONSTRAINT uk_moon_pdf_highlight_annotation UNIQUE (match_id, annotation_id),
    CONSTRAINT fk_moon_pdf_highlight_match FOREIGN KEY (match_id) REFERENCES moon_book_match (id) ON DELETE CASCADE
);
