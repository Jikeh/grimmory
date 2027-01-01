package org.booklore.model.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.Hibernate;

import java.util.Objects;

/**
 * A highlight of a PDF that Moon+ and Grimmory both have, or that Moon+ still has after it was deleted in Grimmory. Also one of Grimmory's that can't be in Moon+'s file:
 * that is only on the phone once the PDF was downloaded with it.
 */
@Entity
@Table(name = "moon_pdf_highlight")
@Getter
@Setter
@NoArgsConstructor
public class MoonPdfHighlightEntity {

    private static final int NOWHERE = -1;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "match_id", nullable = false)
    private Long matchId;

    /** The book whose annotations have it: the file can be moved to another one. */
    @Column(name = "book_id", nullable = false)
    private Long bookId;

    /** In {@link PdfAnnotationEntity#getData()}. */
    @Column(name = "annotation_id", nullable = false)
    private String annotationId;

    @Column(name = "page", nullable = false)
    private int page;

    /** As Moon+ counts them; below 0 for one that isn't in its file. */
    @Column(name = "first_char", nullable = false)
    private int firstChar;

    @Column(name = "last_char", nullable = false)
    private int lastChar;

    @Column(name = "text_hash", nullable = false, length = 64, columnDefinition = "CHAR(64)")
    private String textHash;

    /** Of the color and style that Moon+ said last. */
    @Column(name = "look_hash", nullable = false, length = 64, columnDefinition = "CHAR(64)")
    private String lookHash;

    @Column(name = "note_hash", nullable = false, length = 64, columnDefinition = "CHAR(64)")
    private String noteHash;

    /** Of the color and style that the PDF on the phone has, as far as Grimmory knows. Moon+ shows that, and not what its own file says. */
    @Column(name = "phone_look", nullable = false, length = 64, columnDefinition = "CHAR(64)")
    private String phoneLook;

    @Column(name = "phone_note", nullable = false, length = 64, columnDefinition = "CHAR(64)")
    private String phoneNote;

    /** Whether the PDF on the phone doesn't have it any more. Moon+'s file can go on having it. */
    @Column(name = "phone_gone", nullable = false)
    private boolean phoneGone;

    /** Whether it was sent and the phone hasn't shown yet that it has it. */
    @Column(name = "unconfirmed", nullable = false)
    private boolean unconfirmed;

    /**
     * In Moon+'s last record of it. Null while it was only sent, and 0 when the phone has it from the PDF that it downloaded. When it was deleted and made anew here, the time of that, until
     * Moon+ has a record of it again.
     */
    @Column(name = "moon_time")
    private Long moonTime;

    /** Whether {@link #getMoonTime} is a time. */
    public boolean hasMoonTime() {
        return moonTime != null && moonTime > 0;
    }

    /** Whether the phone has it from a download, and Moon+ has no record of it yet. */
    public boolean cameWithPdf() {
        return moonTime != null && moonTime == 0;
    }

    public boolean isInMoonsFile() {
        return firstChar >= 0;
    }

    /**
     * One of Grimmory's that Moon+'s file doesn't have.
     *
     * @param ownHash of something that no other has, as the text can be on the page twice
     */
    public static MoonPdfHighlightEntity notInMoonsFile(long matchId, long bookId, String annotationId, int page, String ownHash, String look, String note) {
        MoonPdfHighlightEntity one = new MoonPdfHighlightEntity();
        one.matchId = matchId;
        one.bookId = bookId;
        one.annotationId = annotationId;
        one.page = page;
        one.firstChar = NOWHERE;
        one.lastChar = NOWHERE;
        one.textHash = ownHash;
        one.lookHash = look;
        one.noteHash = note;
        one.setOnPhone(look, note);
        return one;
    }

    /** What the PDF on the phone has. */
    public void setOnPhone(String look, String note) {
        phoneLook = look;
        phoneNote = note;
        phoneGone = false;
    }

    @Override
    public final boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || Hibernate.getClass(this) != Hibernate.getClass(o)) return false;
        MoonPdfHighlightEntity that = (MoonPdfHighlightEntity) o;
        return getId() != null && Objects.equals(getId(), that.getId());
    }

    @Override
    public final int hashCode() {
        return Hibernate.getClass(this).hashCode();
    }
}
