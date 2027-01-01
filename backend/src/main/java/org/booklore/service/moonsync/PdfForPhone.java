package org.booklore.service.moonsync;

import java.nio.file.Path;

/**
 * A PDF to be downloaded instead of the one in the library, as it has the user's highlights in it.
 *
 * @param file     to be deleted after that
 * @param fileName of the one in the library
 * @param arrived  to be called once all of it was sent
 */
public record PdfForPhone(Path file, String fileName, Runnable arrived) {
}
