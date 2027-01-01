package org.booklore.model.dto.settings;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Data;

/**
 * Moon+ Reader sync, for the whole instance. Every switch starts off. No secrets: the Google key stays in its file.
 * What each switch does is in {@code docs/moon-sync/switches-guide.md}.
 */
@Data
public class MoonSyncSettings {

    @Valid
    @JsonSetter(nulls = Nulls.SKIP)
    private Connection connection = new Connection();
    @Valid
    @JsonSetter(nulls = Nulls.SKIP)
    private Progress progress = new Progress();
    @Valid
    @JsonSetter(nulls = Nulls.SKIP)
    private Highlights highlights = new Highlights();
    @Valid
    @JsonSetter(nulls = Nulls.SKIP)
    private Running running = new Running();

    @Data
    public static class Connection {
        /** The switch over all others: off, nothing is read from Drive or written anywhere, except to test the connection. */
        private boolean enabled;
        /** Whose books, progress and highlights are synced. */
        private Long linkedUserId;
        private String driveFolderId;
        /** Path of the service account's key file; empty takes {@code app.moon-sync.service-account-file}. */
        private String serviceAccountFile;
    }

    @Data
    public static class Progress {
        private boolean enabled;
        /** Exact positions from Moon+; off, only the percentage. */
        @JsonSetter(nulls = Nulls.SKIP)
        private Formats exactToGrimmory = new Formats();
        /** Positions to Moon+, which are always exact; off, nothing is pushed for the format. */
        @JsonSetter(nulls = Nulls.SKIP)
        private Formats exactToMoon = new Formats();
        /** Make the position file of a book that is read in Grimmory first, for the formats of {@link #exactToMoon}. */
        private boolean startInMoon;
        /** Only once Moon+ has downloaded the book, so that no file is made for one that the phone never gets. Only does something with {@link #startInMoon}. */
        private boolean startOnDownloadOnly;
        @JsonSetter(nulls = Nulls.SKIP)
        private DeviceId deviceId = DeviceId.GRIMMORY;
    }

    @Data
    public static class Formats {
        private boolean epub;
        /** MOBI, AZW and AZW3. */
        private boolean mobi;
        private boolean pdf;
    }

    /** The device ID in the positions Grimmory writes. Moon+ ignores one that carries its own. */
    public enum DeviceId {
        GRIMMORY,
        /** The one Moon+ last wrote, as readsync does. */
        BORROWED
    }

    @Data
    public static class Highlights {
        private boolean toGrimmory;
        private boolean toMoon;
        private boolean deleteInGrimmory;
        private boolean deleteInMoon;
        /** Experimental: make a highlight file for a book Moon+ has none for. */
        private boolean createMoonFiles;
        /** Send new highlights in PDFs, too. Moon+ takes no changes or deletions there, and writes what it gets into the PDF on the phone. */
        private boolean pdfToMoon;
    }

    @Data
    public static class Running {
        /** Compute and record everything, write nothing. */
        private boolean dryRun;
        private boolean sweepEnabled;
        @Min(5)
        @Max(7 * 24 * 60)
        private int sweepIntervalMinutes = 60;
        /** How long the reader waits for Moon+'s position before it opens anyway. With 0 it opens at once, and asks later. */
        @Min(0)
        @Max(30)
        private int pullWaitSeconds = 3;
    }
}
