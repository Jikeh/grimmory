package org.booklore.model.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.booklore.model.enums.MoonSyncDirection;
import org.hibernate.Hibernate;

import java.time.Instant;
import java.util.Objects;

/**
 * A highlight that both sides had, and that was deleted on one of them. Sync deletes it on the other one, too, and keeps what Grimmory had, so
 * that it can be brought back. As long as the phone may still have it, it isn't taken for a new one.
 */
@Entity
@Table(name = "moon_deleted_highlight")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MoonDeletedHighlightEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The linked user whose highlight it was. */
    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "book_id", nullable = false)
    private Long bookId;

    /** The {@link MoonBookMatchEntity}'s. Null once the book is linked to another of Moon+'s files, or to none. */
    @Column(name = "match_id")
    private Long matchId;

    /** Where the deletion goes: to Moon+ when it was deleted here. */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private MoonSyncDirection direction;

    /** When it was deleted here; for one deleted in Moon+, or here without anyone noting it, when a sync noticed that. */
    @Column(name = "deleted_at", nullable = false)
    private Instant deletedAt;

    /** When sync deleted it on the other side. Null as long as it hasn't. */
    @Column(name = "synced_at")
    private Instant syncedAt;

    /** Whether it was deleted here, and no file of Moon+'s own has come without it yet. */
    @Column(name = "awaits_phone", nullable = false)
    private boolean awaitsPhone;

    /** As in {@link MoonHighlightEntity}, like the three that follow. */
    @Column(nullable = false)
    private int chapter;

    @Column(nullable = false)
    private int split;

    @Column(nullable = false)
    private long position;

    @Column(name = "text_hash", nullable = false, length = 64, columnDefinition = "CHAR(64)")
    private String textHash;

    /** Whether Grimmory had added it to Moon+'s file. */
    @Column(name = "made_here", nullable = false)
    private boolean madeHere;

    /** As in {@link AnnotationEntity}, like all that follow. */
    @Column(nullable = false, length = 1000)
    private String cfi;

    @Column(nullable = false, length = 5000)
    private String text;

    @Column(length = 20)
    private String color;

    @Column(length = 50)
    private String style;

    @Column(length = 5000)
    private String note;

    @Column(name = "chapter_title", length = 500)
    private String chapterTitle;

    /** Of a PDF, all of it as the reader stores it. Then there is no CFI, and the place is that in Moon+'s file: start, end and page. */
    @Column(name = "pdf_annotation", columnDefinition = "LONGTEXT")
    private String pdfAnnotation;

    @Override
    public final boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || Hibernate.getClass(this) != Hibernate.getClass(o)) return false;
        MoonDeletedHighlightEntity that = (MoonDeletedHighlightEntity) o;
        return getId() != null && Objects.equals(getId(), that.getId());
    }

    @Override
    public final int hashCode() {
        return Hibernate.getClass(this).hashCode();
    }
}
