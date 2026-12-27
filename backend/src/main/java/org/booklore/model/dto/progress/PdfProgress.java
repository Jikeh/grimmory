package org.booklore.model.dto.progress;

import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Builder
@Data
@AllArgsConstructor
@NoArgsConstructor
public class PdfProgress {
    @NotNull
    Integer page;
    @NotNull
    Float percentage;
    /**
     * Only sent by the server, for a book by itself and when no page is known: how far the PDF was read. {@code percentage} can be that of
     * another of the book's files, which was read later.
     */
    Float percentageInFile;
}
