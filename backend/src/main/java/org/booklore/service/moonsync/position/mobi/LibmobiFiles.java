package org.booklore.service.moonsync.position.mobi;

import org.booklore.service.moonsync.position.epub.BookFiles;
import org.booklore.service.moonsync.position.mobi.LibmobiMarkup.Found;
import org.jspecify.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * The files libmobi makes of a MOBI-family book, which is all that Moon+ has of it (see {@link LibmobiMarkup}): one HTML
 * file for each file of a KF8 book or a single one for a MOBI6 book, stylesheets, drawings, pictures, a table of contents and
 * a package document. A joint file is a KF8 book to it.
 *
 * <p>The package document has none of the book's metadata, which nothing here needs.
 */
final class LibmobiFiles implements BookFiles {

    static final String PACKAGE = "content.opf";
    private static final String CONTENTS = "contents.ncx";

    /** Where in the book file a resource is. */
    private record Resource(long start, int length) {
    }

    /** The extension of a flow that no file refers to in a way that says what it is, and of a missing resource. */
    private static final String UNKNOWN = "dat";
    private static final int MAX_FLOW = 9999;
    private static final String PRINT_REPLICA = "%MOP";

    private final Path book;
    private final Map<String, byte[]> written = new LinkedHashMap<>();
    private final Map<String, Resource> resources;
    private final List<EditedBytes> html;
    private final List<String> names;

    private LibmobiFiles(MobiSource source, List<EditedBytes> html, Map<String, EditedBytes> flows, String contents,
                         Map<Long, String> resourceNames, long firstResource) {
        MobiTextDecoder encoding = source.decoder();
        this.book = source.path();
        this.html = html;
        for (int i = 0; i < html.size(); i++) {
            written.put(htmlName(i), utf8(html.get(i), encoding));
        }
        // Drawings stay in the book's encoding.
        flows.forEach((name, flow) -> written.put(name, name.endsWith(".css") ? utf8(flow, encoding) : flow.toBytes()));
        written.put(CONTENTS, contents.getBytes(StandardCharsets.ISO_8859_1));
        written.put(PACKAGE, packageDocument(html.size()).getBytes(StandardCharsets.UTF_8));
        this.resources = new HashMap<>();
        resourceNames.forEach((number, name) -> resources.put(name, new Resource(source.file().start(firstResource + number),
                source.file().length(firstResource + number))));
        this.names = new ArrayList<>(written.keySet());
        names.addAll(resourceNames.values());
    }

    /** @throws MobiContentException when libmobi can't read the book, or it is one this port doesn't know about */
    static LibmobiFiles of(MobiSource source) {
        MobiHeader header = source.header();
        if (header.kf8() == null && header.others().words() != null) {
            throw new MobiContentException("a dictionary, whose text Moon+'s library adds to");
        }
        // The second half of a joint file uses the resources of the first. When the header doesn't say where they start, libmobi looks at all records.
        MobiHeader.Others first = source.first().others();
        long firstResource = first.resources() == null ? 0 : first.resources();
        Map<Long, String> resources = resources(source.file(), firstResource);
        Long contentsIndex = header.others().contents();
        if (source.kf8() == null) {
            EditedBytes raw = EditedBytes.of(source.text());
            if (raw.bytes().startsWith(PRINT_REPLICA)) {
                throw new MobiContentException("a PDF in a MOBI file");
            }
            String contents = LibmobiContents.xml(source.records(), contentsIndex, null);
            EditedBytes html = LibmobiMarkup.withMobi6Links(raw, contents,
                    number -> resources.getOrDefault(number, resourceName(number, UNKNOWN)));
            return new LibmobiFiles(source, List.of(html), Map.of(), contents, resources, firstResource);
        }
        Kf8Files files = new Kf8Files(source.kf8(), resources);
        String contents = LibmobiContents.xml(source.records(), contentsIndex, files.targets());
        return new LibmobiFiles(source, files.html(), files.flows(), contents, resources, firstResource);
    }

    /** The HTML files, which know which byte of the book's file or text each of theirs is. */
    List<EditedBytes> html() {
        return html;
    }

    static String htmlName(int file) {
        return "part%05d.html".formatted(file);
    }

    private static String flowName(int flow, String extension) {
        return "flow%05d.%s".formatted(flow, extension);
    }

    private static String resourceName(long number, String extension) {
        return "resource%05d.%s".formatted(number, extension);
    }

    @Override
    public List<String> names() {
        return names;
    }

    @Override
    public byte[] read(String name) throws IOException {
        byte[] bytes = written.get(name);
        if (bytes != null) {
            return bytes;
        }
        Resource resource = resources.get(name);
        if (resource == null) {
            throw new IOException("no file " + name);
        }
        try (RandomAccessFile file = new RandomAccessFile(book.toFile(), "r")) {
            byte[] picture = new byte[resource.length()];
            file.seek(resource.start());
            file.readFully(picture);
            return picture;
        }
    }

    @Override
    public long size(String name) {
        return written.containsKey(name) ? written.get(name).length : resources.get(name).length();
    }

    @Override
    public long bookSize() throws IOException {
        return Files.size(book);
    }

    @Override
    public String toString() {
        return book.getFileName().toString();
    }

    private static String packageDocument(int htmlFiles) {
        String items = IntStream.range(0, htmlFiles)
                .mapToObj(i -> "<item id=\"part%d\" href=\"%s\" media-type=\"application/xhtml+xml\"/>".formatted(i, htmlName(i)))
                .collect(Collectors.joining());
        String spine = IntStream.range(0, htmlFiles).mapToObj("<itemref idref=\"part%d\"/>"::formatted).collect(Collectors.joining());
        return """
                <?xml version="1.0"?>
                <package version="2.0" xmlns="http://www.idpf.org/2007/opf"><metadata/>\
                <manifest>%s<item id="ncx" href="%s" media-type="application/x-dtbncx+xml"/></manifest>\
                <spine toc="ncx">%s</spine></package>""".formatted(items, CONTENTS, spine);
    }

    /**
     * {@code mobi_cp1252_to_utf8}: it ends at a zero byte, and makes two bytes that aren't UTF-8 of one that has no character.
     */
    private static byte[] utf8(EditedBytes text, MobiTextDecoder encoding) {
        byte[] bytes = text.toBytes();
        if (encoding != MobiTextDecoder.WINDOWS_1252) {
            return bytes;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(bytes.length);
        for (byte one : bytes) {
            if (one == 0) {
                break;
            }
            String character = encoding.decode(new byte[]{one});
            boolean unknown = character.charAt(0) >= 0x80 && character.charAt(0) < 0xA0;
            out.writeBytes(unknown ? new byte[]{(byte) 0xFF, (byte) 0xFD} : character.getBytes(StandardCharsets.UTF_8));
        }
        return out.toByteArray();
    }

    // ---- Resources (mobi_reconstruct_resources) ----

    /** The names of the pictures and other resources, by their number. Records that are neither count as well. */
    private static Map<Long, String> resources(MobiRecords records, long first) {
        Map<Long, String> names = new LinkedHashMap<>();
        for (long number = 0; records.has(first + number); number++) {
            byte[] start = records.start(first + number, 8);
            int length = records.length(first + number);
            if (length >= 4 && (MobiBytes.hasMagic(start, 0, "BOUNDARY") || MobiBytes.hasMagic(start, 0, "\u00E9\u008E\r\n"))) {
                break;
            }
            String extension = length < 4 ? null : extension(start, length);
            if (extension != null) {
                names.put(number, resourceName(number, extension));
            }
        }
        return names;
    }

    private static @Nullable String extension(byte[] start, int length) {
        if (MobiBytes.hasMagic(start, 0, "\u00FF\u00D8\u00FF")) {
            return "jpg";
        }
        if (MobiBytes.hasMagic(start, 0, "GIF8")) {
            return "gif";
        }
        if (MobiBytes.hasMagic(start, 0, "\u0089PNG\r\n\u001A\n")) {
            return "png";
        }
        if (MobiBytes.hasMagic(start, 0, "FONT")) {
            return "ttf"; // or otf, which only its unpacked content says; only stylesheets refer to one
        }
        if (MobiBytes.hasMagic(start, 0, "BM") && length >= 6) {
            return length == (MobiBytes.uint8(start, 2) | MobiBytes.uint8(start, 3) << 8 | MobiBytes.uint8(start, 4) << 16
                    | (long) MobiBytes.uint8(start, 5) << 24) ? "bmp" : null;
        }
        return MobiBytes.hasMagic(start, 0, "AUDI") ? "mp3" : MobiBytes.hasMagic(start, 0, "VIDE") ? "mpg" : null;
    }

    // ---- KF8 (mobi_reconstruct_parts, mobi_get_id_by_posoff, mobi_determine_flowpart_type) ----

    private static final class Kf8Files {

        private final Kf8Text text;
        private final Map<Long, String> resources;
        private final List<EditedBytes> assembled = new ArrayList<>();
        private final List<Integer> fileOfFragment = new ArrayList<>();
        private final List<String> flowTypes = new ArrayList<>();

        private Kf8Files(Kf8Text text, Map<Long, String> resources) {
            this.text = text;
            this.resources = resources;
            MobiBudget moved = Kf8Text.budget();
            int start = 0;
            for (int i = 0; i < text.files().size(); i++) {
                Kf8Text.File file = text.files().get(i);
                requireLibmobiReadsAlike(i, file, start);
                assembled.add(EditedBytes.of(text.assembled(i, moved)));
                for (MobiIndex.Entry _ : file.fragments()) {
                    fileOfFragment.add(i);
                }
                start += file.size();
            }
            String all = new String(MobiBytes.slice(text.text(), 0, text.flows().isEmpty() ? text.text().length : text.flows().getFirst().end()),
                    StandardCharsets.ISO_8859_1);
            for (int i = 0; i < text.flows().size(); i++) {
                flowTypes.add(i == 0 ? "html" : flowType(all, i));
            }
        }

        /**
         * libmobi counts where a file starts from the sizes of those before it, and looks for the place of a fragment only from
         * the one before it on. In a regular book that is the same.
         */
        private static void requireLibmobiReadsAlike(int index, Kf8Text.File file, int start) {
            int last = file.start();
            boolean alike = file.start() == start;
            for (MobiIndex.Entry fragment : file.fragments()) {
                int at = Kf8Text.insertPosition(fragment);
                alike &= at > last && fragment.value(FRAGMENT_FILE, 0) == index;
                last = at;
            }
            if (!alike) {
                throw new MobiContentException("Moon+'s library puts file " + index + " together in another way");
            }
        }

        private static final int FRAGMENT_FILE = 3;

        /** The number in the address it looks for is a decimal one, so from the tenth on it is that of another flow, or none. */
        private static String flowType(String files, int flow) {
            Found reference = flow > MAX_FLOW ? null
                    : LibmobiMarkup.kf8Link(files, 0, false, "\"kindle:flow:%04d?mime=".formatted(flow));
            return reference == null ? UNKNOWN : reference.value().contains("text/css") ? "css"
                    : reference.value().contains("image/svg+xml") ? "svg" : UNKNOWN;
        }

        /** With the preference for {@code id} or {@code name} that the links before it left ({@code pref_attr}). */
        LibmobiMarkup.Kf8Targets targets() {
            return new LibmobiMarkup.Kf8Targets() {

                private String first = "id";

                @Override
                public String place(int fragment, int offset) {
                    if (fragment >= fileOfFragment.size()) {
                        throw new MobiContentException("a link to fragment " + fragment + ", which doesn't exist");
                    }
                    int file = fileOfFragment.get(fragment);
                    int at = Kf8Text.insertPosition(text.fragments().get(fragment)) - text.files().get(file).start() + offset;
                    String html = assembled.get(file).bytes();
                    if (at > html.length()) {
                        throw new MobiContentException("a link to a place after the end of file " + file);
                    }
                    String other = first.equals("id") ? "name" : "id";
                    Found id = LibmobiMarkup.attribute(html, at, first, true);
                    if (id == null) {
                        id = LibmobiMarkup.attribute(html, at, other, true);
                        first = id == null ? first : other;
                    }
                    return offset == 0 ? htmlName(file) : htmlName(file) + "#" + (id == null ? "" : id.value());
                }

                @Override
                public @Nullable String flow(int number) {
                    return number < flowTypes.size() ? flowName(number, flowTypes.get(number)) : null;
                }

                @Override
                public @Nullable String resource(int number) {
                    return resources.get((long) number);
                }
            };
        }

        List<EditedBytes> html() {
            return assembled.stream().map(file -> LibmobiMarkup.withoutAids(LibmobiMarkup.withKf8Links(file, false, targets()))).toList();
        }

        Map<String, EditedBytes> flows() {
            Map<String, EditedBytes> flows = new LinkedHashMap<>();
            for (int i = 1; i < flowTypes.size(); i++) {
                EditedBytes flow = EditedBytes.of(text.flow(i));
                flows.put(flowName(i, flowTypes.get(i)), LibmobiMarkup.withKf8Links(flow, flowTypes.get(i).equals("css"), targets()));
            }
            return flows;
        }
    }
}
