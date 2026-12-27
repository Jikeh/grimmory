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
     * Of the colour, style and note that the highlight had in Moon+ when it was last looked at. Moon+'s has changed when it has
     * others now, and Grimmory's when that has others than these.
     */
    @Column(name = "content_hash", nullable = false, length = 64, columnDefinition = "CHAR(64)")
    private String contentHash;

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
