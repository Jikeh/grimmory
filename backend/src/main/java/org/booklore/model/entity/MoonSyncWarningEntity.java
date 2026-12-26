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
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.model.enums.MoonWarningKind;
import org.booklore.service.moonsync.store.MoonStoreException;
import org.hibernate.Hibernate;

import java.time.Instant;
import java.util.Objects;

/** Something that is wrong with Moon+ sync, or was. At most one of a kind is open: for the user, or for the linked book file. */
@Entity
@Table(name = "moon_sync_warning")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MoonSyncWarningEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The linked user. */
    @Column(name = "user_id", nullable = false)
    private Long userId;

    /** Null when it is about every book, see {@link MoonWarningKind#isGeneral}. The database deletes the warning with it. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "match_id")
    private MoonBookMatchEntity match;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private MoonWarningKind kind;

    /** What came of the book's sync. */
    @Enumerated(EnumType.STRING)
    @Column(length = 30)
    private MoonSyncResult result;

    /** What is wrong with Moon+'s folder. */
    @Enumerated(EnumType.STRING)
    @Column(length = 30)
    private MoonStoreException.Problem problem;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    /** Null while it is open. */
    @Column(name = "cleared_at")
    private Instant clearedAt;

    @Override
    public final boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || Hibernate.getClass(this) != Hibernate.getClass(o)) return false;
        MoonSyncWarningEntity that = (MoonSyncWarningEntity) o;
        return getId() != null && Objects.equals(getId(), that.getId());
    }

    @Override
    public final int hashCode() {
        return Hibernate.getClass(this).hashCode();
    }
}
