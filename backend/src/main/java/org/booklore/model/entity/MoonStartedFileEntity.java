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
 * The position file, the highlight file or both that Grimmory made in Moon+'s folder for a book. Apart from the book's link, which can go to another of
 * Moon+'s files, or be made anew: what Grimmory left in the folder is still its own then.
 */
@Entity
@Table(name = "moon_started_file")
@Getter
@Setter
@NoArgsConstructor
public class MoonStartedFileEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The linked user it was made for. */
    @Column(name = "user_id", nullable = false)
    private Long userId;

    /** The {@link BookFileEntity}'s. */
    @Column(name = "book_file_id", nullable = false)
    private Long bookFileId;

    /** As in {@link MoonBookMatchEntity#getMoonFileName}. */
    @Column(name = "moon_file_name", nullable = false, length = 500)
    private String moonFileName;

    /**
     * Of the position file as Grimmory made it, or as it was before Grimmory wrote over it last. While the file has this or {@link #nextMd5}, Moon+ hasn't written
     * to it. Null when Grimmory made none, or Moon+ has.
     */
    @Column(length = 32)
    private String md5;

    /** Of what Grimmory wrote over that, also when Google's answer got lost, so that nobody knows whether it is there. Null as long as it wrote over none. */
    @Column(name = "next_md5", length = 32)
    private String nextMd5;

    /** {@link #md5} of the highlight file. */
    @Column(name = "notes_md5", length = 32)
    private String notesMd5;

    /** {@link #nextMd5} of the highlight file. */
    @Column(name = "next_notes_md5", length = 32)
    private String nextNotesMd5;

    /** Whether Moon+ has written a file under this name, so that the phone has the book under it. */
    @Column(name = "known_in_moon", nullable = false)
    private boolean knownInMoon;

    @Override
    public final boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || Hibernate.getClass(this) != Hibernate.getClass(o)) return false;
        MoonStartedFileEntity that = (MoonStartedFileEntity) o;
        return getId() != null && Objects.equals(getId(), that.getId());
    }

    @Override
    public final int hashCode() {
        return Hibernate.getClass(this).hashCode();
    }
}
