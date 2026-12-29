package org.booklore.model.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.booklore.model.enums.MoonSentHighlight;
import org.hibernate.Hibernate;

import java.util.Objects;

/**
 * A highlight that both Moon+ and Grimmory have. The database deletes it with the link of the book, and with Grimmory's
 * highlight.
 *
 * <p>Moon+ knows a highlight by where it starts, and numbers all of them anew in every upload. So does this, together with its
 * text: Moon+ can have two that start at the same character.
 */
@Entity
@Table(name = "moon_highlight")
@Getter
@Setter
@NoArgsConstructor
public class MoonHighlightEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The {@link MoonBookMatchEntity}'s. */
    @Column(name = "match_id", nullable = false)
    private Long matchId;

    /** The {@link AnnotationEntity}'s. */
    @Column(name = "annotation_id", nullable = false)
    private Long annotationId;

    @Column(nullable = false)
    private int chapter;

    @Column(nullable = false)
    private int split;

    @Column(nullable = false)
    private long position;

    @Column(name = "text_hash", nullable = false, length = 64, columnDefinition = "CHAR(64)")
    private String textHash;

    /**
     * Of the last colour and style that both sides had, or that Grimmory had when Moon+'s were newer but may not come here. Moon+'s
     * have changed when they are others now, and Grimmory's when those are others than these.
     */
    @Column(name = "look_hash", nullable = false, length = 64, columnDefinition = "CHAR(64)")
    private String lookHash;

    /** The same of the note. */
    @Column(name = "note_hash", nullable = false, length = 64, columnDefinition = "CHAR(64)")
    private String noteHash;

    /** Whether Grimmory added it to Moon+'s file. */
    @Column(name = "made_here", nullable = false)
    private boolean madeHere;

    /** What Grimmory sent about it that no file of Moon+'s own had yet: the phone may not have seen it. Null for nothing. */
    @Enumerated(EnumType.STRING)
    @Column(length = 10)
    private MoonSentHighlight sent;

    /**
     * The time in milliseconds that Moon+'s highlight got when Grimmory sent its colour and style. A change on the phone after that has a
     * later one. Null when none was sent that no file of Moon+'s own had yet.
     */
    @Column(name = "look_sent_time")
    private Long lookSentTime;

    /** The same of the note. */
    @Column(name = "note_sent_time")
    private Long noteSentTime;

    /**
     * Set when Moon+'s own file had something else at the same place, by which the phone loses this one without anyone deleting it. A record of a deleted
     * highlight at that place is of this one, and not of another one, if its time, in milliseconds, is at least this. Null when the last such file had nothing else there.
     */
    @Column(name = "at_risk_time")
    private Long atRiskTime;

    /** The hashes of the colours and styles that Grimmory replaced there meanwhile, by blanks: what the phone may still have. Null for none. */
    @Column(name = "replaced_looks", columnDefinition = "TEXT")
    private String replacedLooks;

    /** The same of the note. */
    @Column(name = "replaced_notes", columnDefinition = "TEXT")
    private String replacedNotes;

    @Override
    public final boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || Hibernate.getClass(this) != Hibernate.getClass(o)) return false;
        MoonHighlightEntity that = (MoonHighlightEntity) o;
        return getId() != null && Objects.equals(getId(), that.getId());
    }

    @Override
    public final int hashCode() {
        return Hibernate.getClass(this).hashCode();
    }
}
