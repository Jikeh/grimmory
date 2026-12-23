package org.booklore.service.moonsync.harness;

import org.booklore.service.moonsync.position.epub.EpubContentException;
import org.booklore.service.moonsync.position.epub.EpubPackage;
import tools.jackson.databind.JsonNode;

import java.util.Optional;
import java.util.stream.IntStream;

/** What the comparisons of whole EPUBs have in common. */
interface EpubHarnessComparison extends HarnessComparison {

    /** readsync looks for a spine file by its href as it is written, so it can't read what Java, like the reader, finds. */
    @Override
    default Optional<String> exemption(HarnessInput input, JsonNode reference, JsonNode java) {
        EpubPackage epub;
        try {
            epub = EpubPackage.read(input.path());
        } catch (EpubContentException e) {
            return Optional.empty();
        }
        String folder = epub.opfDir().isEmpty() ? "" : epub.opfDir() + "/";
        return IntStream.range(0, epub.spineLength()).allMatch(i -> epub.spinePath(i).equals(folder + epub.spineHref(i)))
                ? Optional.empty()
                : Optional.of("a spine file with an encoded or ../ href, which readsync doesn't find");
    }
}
