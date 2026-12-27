package org.booklore.model.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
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
import org.booklore.convertor.MoonHighlightChangesConverter;
import org.booklore.model.dto.moonsync.MoonHighlightChanges;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncKind;
import org.booklore.model.enums.MoonSyncNote;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.model.enums.ReadStatus;
import org.booklore.service.moonsync.store.MoonStoreException;
import org.hibernate.Hibernate;

import java.time.Instant;
import java.util.Objects;

/** One thing Moon+ sync did with a book file, or decided not to do. */
@Entity
@Table(name = "moon_sync_history")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MoonSyncHistoryEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The linked user it was done for. */
    @Column(name = "user_id", nullable = false)
    private Long userId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "book_file_id", nullable = false)
    private BookFileEntity bookFile;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private MoonSyncDirection direction;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private MoonSyncKind kind;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private MoonSyncResult result;

    @Enumerated(EnumType.STRING)
    @Column(length = 30)
    private MoonSyncNote note;

    /** What was wrong with Moon+'s folder. */
    @Enumerated(EnumType.STRING)
    @Column(length = 30)
    private MoonStoreException.Problem problem;

    @Column(name = "moon_file_name", nullable = false, length = 500)
    private String moonFileName;

    /** Moon+'s position without its device and percentage, which differ for one place. */
    @Column(name = "moon_place", length = 50)
    private String moonPlace;

    /** Grimmory's position before it was replaced, or the one to be sent to Moon+. */
    @Column(name = "grimmory_position", length = 1000)
    private String grimmoryPosition;

    @Column(name = "grimmory_percent")
    private Float grimmoryPercent;

    /**
     * How far the book was read, when that was in another of its files, read later than this one: then the book's page shows
     * that one's progress. Null otherwise.
     */
    @Column(name = "book_percent")
    private Float bookPercent;

    /**
     * What Moon+'s position is in Grimmory, whether it was applied or not. Of one sent to Moon+ only the percentage it says;
     * of one undone, what Grimmory went back to.
     */
    @Column(name = "incoming_position", length = 1000)
    private String incomingPosition;

    @Column(name = "incoming_percent")
    private Float incomingPercent;

    /** When the position that was taken over was read, as it was saved with it. Null for others, and before V154. */
    @Column(name = "read_at")
    private Instant readAt;

    /** When the file was read last before that. */
    @Column(name = "read_before")
    private Instant readBefore;

    /** The book's status before the position was taken over; null when it had none. */
    @Enumerated(EnumType.STRING)
    @Column(name = "status_before", length = 30)
    private ReadStatus statusBefore;

    /** What was done with highlights. Null for others. */
    @Convert(converter = MoonHighlightChangesConverter.class)
    @Column(columnDefinition = "JSON")
    private MoonHighlightChanges highlights;

    /** Only worked out: nothing was changed. */
    @Column(name = "dry_run", nullable = false)
    private boolean dryRun;

    /** Where Grimmory was, as the book's page showed it. */
    public Float getShownPercent() {
        return bookPercent != null ? bookPercent : grimmoryPercent;
    }

    @Override
    public final boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || Hibernate.getClass(this) != Hibernate.getClass(o)) return false;
        MoonSyncHistoryEntity that = (MoonSyncHistoryEntity) o;
        return getId() != null && Objects.equals(getId(), that.getId());
    }

    @Override
    public final int hashCode() {
        return Hibernate.getClass(this).hashCode();
    }
}
