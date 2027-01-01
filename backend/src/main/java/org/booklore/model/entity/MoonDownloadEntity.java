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

import java.time.Instant;
import java.util.Objects;

/** A book file that a user's Moon+ downloaded from the OPDS catalog, the last time that it did. */
@Entity
@Table(name = "moon_download")
@Getter
@Setter
@NoArgsConstructor
public class MoonDownloadEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    /** The {@link BookFileEntity}'s. */
    @Column(name = "book_file_id", nullable = false)
    private Long bookFileId;

    /** The name that Moon+ gave it, by the title and authors at that time. Of a long name only the beginning is known. */
    @Column(name = "moon_file_name", nullable = false, length = 500)
    private String moonFileName;

    /** In bytes, at that time. Null when it isn't known. */
    @Column(name = "file_size")
    private Long fileSize;

    /** Null for one from before that was written down. */
    @Column(name = "downloaded_at")
    private Instant downloadedAt;

    /**
     * What the phone calls the copy that the book was linked to before, and that Moon+ had written something for, if there was one. Of several downloads that nobody opened,
     * the one before all of them.
     */
    @Column(name = "older_copy", length = 500)
    private String olderCopy;

    /** Those that the PDF had in it, for when the book is linked: see {@code MoonPdfHighlightService}. */
    @Column(name = "pdf_highlights", columnDefinition = "MEDIUMTEXT")
    private String pdfHighlights;

    @Override
    public final boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || Hibernate.getClass(this) != Hibernate.getClass(o)) return false;
        MoonDownloadEntity that = (MoonDownloadEntity) o;
        return getId() != null && Objects.equals(getId(), that.getId());
    }

    @Override
    public final int hashCode() {
        return Hibernate.getClass(this).hashCode();
    }
}
