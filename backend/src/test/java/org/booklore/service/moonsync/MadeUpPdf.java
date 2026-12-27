package org.booklore.service.moonsync;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static java.nio.charset.StandardCharsets.US_ASCII;

/** A PDF of blank pages. */
final class MadeUpPdf {

    /** As many as the PDF that a phone's positions were captured in ({@code moonsync/device/cs-for-dummies-pdf.json}). */
    static final int PAGES = 338;

    private MadeUpPdf() {
    }

    static Path write(Path pdf, int pages) {
        List<String> objects = new ArrayList<>();
        objects.add("<</Type/Catalog/Pages 2 0 R>>");
        objects.add("<</Type/Pages/Count " + pages + "/Kids[" + IntStream.range(0, pages).mapToObj(i -> i + 3 + " 0 R").collect(Collectors.joining(" ")) + "]>>");
        IntStream.range(0, pages).forEach(_ -> objects.add("<</Type/Page/Parent 2 0 R/MediaBox[0 0 200 300]>>"));

        StringBuilder file = new StringBuilder("%PDF-1.4\n");
        StringBuilder offsets = new StringBuilder("0000000000 65535 f \n");
        for (int i = 0; i < objects.size(); i++) {
            offsets.append("%010d 00000 n \n".formatted(file.length()));
            file.append(i + 1).append(" 0 obj").append(objects.get(i)).append("endobj\n");
        }
        int table = file.length();
        int size = objects.size() + 1;
        file.append("xref\n0 ").append(size).append('\n').append(offsets)
                .append("trailer<</Root 1 0 R/Size ").append(size).append(">>\nstartxref\n").append(table).append("\n%%EOF\n");
        try {
            return Files.write(pdf, file.toString().getBytes(US_ASCII));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
