package org.booklore.model.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.Hibernate;

import java.time.Instant;
import java.util.Objects;

/**
 * Both sides of a linked book file as Moon+ sync last saw them, to tell which one changed since. The database deletes it
 * with its match.
 */
@Entity
@Table(name = "moon_sync_state")
@Getter
@Setter
@NoArgsConstructor
public class MoonSyncStateEntity {

    /** The {@link MoonBookMatchEntity}'s. */
    @Id
    @Column(name = "match_id")
    private Long matchId;

    /** Of the {@code .po} that was looked at last. */
    @Column(name = "moon_modified_at", nullable = false)
    private Instant moonModifiedAt;

    @Column(name = "moon_md5", nullable = false, length = 32)
    private String moonMd5;

    /**
     * The last {@code .po} that was taken for Moon+'s position, whichever side won: an old one uploaded again isn't. Also one
     * Grimmory wrote.
     */
    @Column(name = "moon_position", nullable = false)
    private String moonPosition;

    /** Whether {@link #moonPosition} was found to lead to no exact place in the book. */
    @Column(name = "position_unresolvable", nullable = false)
    private boolean positionUnresolvable;

    /** Whether Grimmory was at {@link #moonPosition} then, or was brought there. False when its own position was kept. */
    @Column(name = "in_step", nullable = false)
    private boolean inStep;

    /**
     * Whether Grimmory's position is to go to Moon+ although nobody has read on in Grimmory since: it was the newer one,
     * or someone chose it, went back to it, or read on while the choice was open.
     */
    @Column(name = "overwrite_moon", nullable = false)
    private boolean overwriteMoon;

    /** The place in Moon+'s file that was left alone, until it is settled which side is to be kept. */
    @Column(name = "skipped_place", length = 50)
    private String skippedPlace;

    /** Grimmory's position when both sides were last compared. */
    @Column(name = "grimmory_position", length = 1000)
    private String grimmoryPosition;

    @Column(name = "grimmory_percent")
    private Float grimmoryPercent;

    @Override
    public final boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || Hibernate.getClass(this) != Hibernate.getClass(o)) return false;
        MoonSyncStateEntity that = (MoonSyncStateEntity) o;
        return getMatchId() != null && Objects.equals(getMatchId(), that.getMatchId());
    }

    @Override
    public final int hashCode() {
        return Hibernate.getClass(this).hashCode();
    }
}
