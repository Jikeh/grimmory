package org.booklore.model.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.booklore.model.enums.MoonNameMatch;

import java.time.Instant;

/** A confirmed match between one of Moon+'s books and a book file. It is kept, also when the book file is renamed; see {@link #matchedBy}. */
@Entity
@Table(name = "moon_book_match")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MoonBookMatchEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The linked user it was made for: another user's library and progress are not the same. */
    @Column(name = "user_id", nullable = false)
    private Long userId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "book_file_id", nullable = false)
    private BookFileEntity bookFile;

    /** The name of the book's file on the phone: its files on Drive without {@code .po} or {@code .an}. */
    @Column(name = "moon_file_name", nullable = false, length = 500)
    private String moonFileName;

    /**
     * How this was the book file's name. A match gives way to a better name, and that can't be told from the names later: the book file
     * may have been renamed, and its title or authors changed.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "matched_by", nullable = false, length = 20)
    private MoonNameMatch matchedBy;

    /**
     * Whether Moon+ opened the book without knowing Grimmory's place, or may have: that waited in a file that Grimmory had made under another
     * name, or came only after the book was opened, or never, as without a spare file or when its name
     * couldn't be known. Or whether both had a place of their own when they were first synced. Until Grimmory's is there, or both sides agree, or someone has chosen
     * where it isn't sent.
     */
    @Column(name = "place_unknown", nullable = false)
    private boolean placeUnknown;

    @Column(name = "matched_at", nullable = false)
    private Instant matchedAt;

    /** What the book file held when it was linked. Null when the file couldn't be read. */
    @Column(name = "content_hash", length = 128)
    private String contentHash;

    /** The MD5 of Moon+'s highlight file when its highlights last came to Grimmory, or of the one that Grimmory wrote then. Null before that. */
    @Column(name = "highlights_md5", length = 32)
    private String highlightsMd5;

    /** The ID of the book that the linked file was in then, and that has the highlights. */
    @Column(name = "highlights_book_id")
    private Long highlightsBookId;

    /**
     * Where the notes started, bookmarks as well, in the last highlight file that was looked at, whichever way highlights were synced. Null before
     * that, or when a version did that didn't write it down.
     */
    @Column(name = "highlights_places", columnDefinition = "MEDIUMTEXT")
    private String highlightsPlaces;

    /** Whether what was deleted in Moon+ was deleted here, too, when its highlights last came to Grimmory. */
    @Column(name = "highlights_deletions_seen", nullable = false)
    private boolean highlightsDeletionsSeen;

    /**
     * Of Moon+'s highlight file, Grimmory's highlights and what else decides about sending these, when that was last done. While it stays the same, there is nothing
     * to send.
     */
    @Column(name = "highlights_sent_hash", length = 64, columnDefinition = "CHAR(64)")
    private String highlightsSentHash;

    /** The MD5 of the highlight file that Grimmory wrote last. While it is there, it says nothing about what the phone has. */
    @Column(name = "highlights_written_md5", length = 32)
    private String highlightsWrittenMd5;

    /** The same of the one that it set out to write last. It is there, too, if only Google's answer was lost. */
    @Column(name = "highlights_writing_md5", length = 32)
    private String highlightsWritingMd5;

    /**
     * How large the phone's copy of the book is, in bytes, by the last highlight file of Moon+'s own that said so, or by one that an older version of Grimmory
     * wrote to since, which left the size as it was. Null before that.
     */
    @Column(name = "phone_size")
    private Long phoneSize;

    /** When that file was written. */
    @Column(name = "phone_size_at")
    private Instant phoneSizeAt;

    /** Grimmory's position when the file was last opened there without anyone reading on. While it is still there, that isn't news. */
    @Column(name = "opened_position", length = 1000)
    private String openedPosition;

    @Column(name = "opened_percent")
    private Float openedPercent;

    /** Whether someone had read on to {@link #openedPosition} before they only opened the file there, and it is still to be sent. */
    @Column(name = "opened_unsent", nullable = false)
    private boolean openedUnsent;

    /** Whether Moon+'s folder has had a highlight file for the link, as far as a sync has seen or made one. */
    public boolean hasHadHighlightFile() {
        return highlightsPlaces != null || highlightsMd5 != null;
    }

    /** Whether Grimmory wrote a highlight file with this MD5 last, or set out to. */
    public boolean isHighlightsWrittenAs(String md5) {
        return md5.equals(highlightsWrittenMd5) || md5.equals(highlightsWritingMd5);
    }

    /** All that is known of the highlight file: the book gets another one, or none. */
    public void forgetHighlightFile() {
        highlightsMd5 = null;
        highlightsBookId = null;
        highlightsPlaces = null;
        highlightsDeletionsSeen = false;
        highlightsSentHash = null;
        highlightsWrittenMd5 = null;
        highlightsWritingMd5 = null;
    }
}
