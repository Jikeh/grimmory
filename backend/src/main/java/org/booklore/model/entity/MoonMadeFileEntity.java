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
 * A position or highlight file that Grimmory made in Moon+'s folder, or gave its name there, until Moon+ writes to it. Apart from the book's link, which can go to another of Moon+'s
 * files, or be made anew: what Grimmory left in the folder is still its own then.
 */
@Entity
@Table(name = "moon_made_file")
@Getter
@Setter
@NoArgsConstructor
public class MoonMadeFileEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The linked user it was made for. */
    @Column(name = "user_id", nullable = false)
    private Long userId;

    /** The {@link BookFileEntity}'s that it was made for, or that was linked to it last. Null once that is gone: the file in Moon+'s folder is still there. */
    @Column(name = "book_file_id")
    private Long bookFileId;

    /**
     * The ID of the book that its highlights were sent from, or came to since. The book file can be in another one by now. Null when it was in several, and for a file that is
     * {@link #fromMoon}. It only says something about highlight files.
     */
    @Column(name = "book_id")
    private Long bookId;

    /** Of the file itself: {@link MoonBookMatchEntity#getMoonFileName} with {@code .po} or {@code .an}. */
    @Column(name = "moon_file_name", nullable = false, length = 503)
    private String moonFileName;

    /**
     * Of the file as Grimmory made it, or as it was before Grimmory wrote over it last, or set out to make it again. While it has this or {@link #nextMd5}, Moon+
     * hasn't written to it.
     */
    @Column(nullable = false, length = 32)
    private String md5;

    /** Of what Grimmory wrote then, also when Google's answer got lost, so that nobody knows whether it is there. Null as long as it only made the file once. */
    @Column(name = "next_md5", length = 32)
    private String nextMd5;

    /**
     * Whether it is a highlight file that Moon+ wrote, and that Grimmory only gave its name, and has written to since at most. So what is in it isn't only Grimmory's,
     * but Moon+ hasn't written to it under this name.
     */
    @Column(name = "from_moon", nullable = false)
    private boolean fromMoon;

    /** Whether Moon+ is known to have written either of the book's two files, now or before, so that the phone has the book under this name. */
    @Column(name = "known_in_moon", nullable = false)
    private boolean knownInMoon;

    @Override
    public final boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || Hibernate.getClass(this) != Hibernate.getClass(o)) return false;
        MoonMadeFileEntity that = (MoonMadeFileEntity) o;
        return getId() != null && Objects.equals(getId(), that.getId());
    }

    @Override
    public final int hashCode() {
        return Hibernate.getClass(this).hashCode();
    }
}
