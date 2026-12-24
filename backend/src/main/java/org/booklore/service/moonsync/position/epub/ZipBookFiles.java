package org.booklore.service.moonsync.position.epub;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/**
 * The files in an EPUB. Their names are read once, their content from the file on demand. Names without the UTF-8 flag are
 * read as CP437, as Python's {@code zipfile} does.
 */
final class ZipBookFiles implements BookFiles {

    private static final Charset NAME_FALLBACK = Charset.forName("IBM437");

    private final Path file;
    private final List<String> names;
    private final Map<String, Long> sizes = new HashMap<>();

    private ZipBookFiles(Path file, ZipFile zip) {
        this.file = file;
        this.names = zip.stream().map(ZipEntry::getName).toList();
        names.forEach(name -> sizes.computeIfAbsent(name, n -> Math.max(0, zip.getEntry(n).getSize())));
    }

    /** @throws EpubContentException when it isn't a zip file */
    static ZipBookFiles of(Path file) throws IOException {
        try (ZipFile zip = open(file)) {
            return new ZipBookFiles(file, zip);
        }
    }

    private static ZipFile open(Path file) throws IOException {
        try {
            return new ZipFile(file.toFile(), NAME_FALLBACK);
        } catch (ZipException e) {
            throw new EpubContentException("not a zip file: " + file.getFileName(), e);
        }
    }

    @Override
    public List<String> names() {
        return names;
    }

    @Override
    public byte[] read(String name) throws IOException {
        try (ZipFile zip = open(file)) {
            ZipEntry entry = zip.getEntry(name);
            if (entry == null) {
                throw new IOException(name + " is gone from the file");
            }
            try (InputStream in = zip.getInputStream(entry)) {
                return in.readAllBytes();
            }
        }
    }

    @Override
    public long size(String name) {
        return sizes.getOrDefault(name, 0L);
    }

    @Override
    public long bookSize() throws IOException {
        return Files.size(file);
    }

    @Override
    public String toString() {
        return file.getFileName().toString();
    }
}
