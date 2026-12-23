package org.booklore.model.entity;

import jakarta.persistence.*;
import lombok.*;
import org.booklore.service.moonsync.matching.MoonMatchStrategy;

import java.time.Instant;

/** A confirmed match between one of Moon+'s books and a book file. It is kept and never scored again. */
@Entity
@Table(name = "moon_book_match")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MoonBookMatchEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The linked user it was made for: another user's library and progress are not the same. */
    @Column(name = "user_id", nullable = false)
    private Long userId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "book_file_id", nullable = false)
    private BookFileEntity bookFile;

    /** The name of the book's file on the phone: its files on Drive without {@code .po} or {@code .an}. */
    @Column(name = "moon_file_name", nullable = false, length = 500)
    private String moonFileName;

    @Enumerated(EnumType.STRING)
    @Column(name = "strategy", nullable = false, length = 32)
    private MoonMatchStrategy strategy;

    @Column(name = "confidence", nullable = false)
    private double confidence;

    @Column(name = "matched_at", nullable = false)
    private Instant matchedAt;
}
