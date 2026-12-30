package org.booklore.service.moonsync.position.epub;

import org.jspecify.annotations.Nullable;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.ToLongFunction;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * An EPUB's package structure, or that of the files Moon+'s library makes of a MOBI-family book ({@link #ofMobi}), as Moon+ sync
 * needs it: the spine (in reading order, as manifest hrefs), the NCX
 * navPoints, and each spine item's content. A port of readsync's {@code EpubContentCache}
 * ({@code connectors/grimmory/epub_content.py}), which the differential harness compares it against
 * ({@code epub-structure}); its rules are kept as they are, including where they are lenient, except how a spine file is
 * found (the last one):
 * <ul>
 *   <li>{@code META-INF/container.xml}'s first {@code rootfile} names the package document; paths in the zip are
 *       matched exactly, then case-insensitively.</li>
 *   <li>The spine is the {@code itemref}s whose {@code idref} names a manifest item; an {@code itemref} without
 *       {@code idref} is skipped, one naming no manifest item fails the book.</li>
 *   <li>The NCX is the manifest item {@code <spine toc>} names, else the first item with the NCX media type. It is
 *       read leniently: anything wrong with it means "no NCX", never a failed book. Navpoints are flattened in
 *       document order; one without {@code content/@src} is skipped, one without a usable {@code playOrder} kept.</li>
 *   <li>The NCX is <em>trusted</em> (Moon+'s chapter index is an ordinal into it, not a spine index) when it has more
 *       than one navPoint: every single-navPoint NCX in readsync's 26-book corpus was a generator stub.</li>
 *   <li>Hrefs resolve by joining them to the package document's folder. Where the zip has no such file, a spine href
 *       is percent-decoded and its {@code ../} followed, as Grimmory's reader does; readsync doesn't find it, and the
 *       NCX's own href isn't resolved that way here either. An NCX href matches a spine href when both are equal after
 *       percent-decoding.</li>
 * </ul>
 * Spine content must be UTF-8.
 */
public final class EpubPackage {

    private static final String CONTAINER_NS = "urn:oasis:names:tc:opendocument:xmlns:container";
    private static final String OPF_NS = "http://www.idpf.org/2007/opf";
    private static final String NCX_NS = "http://www.daisy.org/z3986/2005/ncx/";
    private static final String NCX_MEDIA_TYPE = "application/x-dtbncx+xml";
    /** {@code BaseEBook.Chapter}: a label longer than the first keeps as many characters as the second. */
    private static final int LONGEST_LABEL = 403;
    private static final int CUT_LABEL = 400;
    /** A {@code navPoint} start tag, with or without a prefix, in lower-cased text. */
    private static final Pattern NAV_POINT_TAG = Pattern.compile("<(?:[a-z0-9_.-]+:)?navpoint[\\s>/]");
    /** Python's {@code int()}: optional surrounding whitespace and sign, decimal digits, single underscores between. */
    private static final Pattern PYTHON_INT = Pattern.compile("([+-]?)(\\p{Nd}+(?:_\\p{Nd}+)*)");
    private static final DocumentBuilderFactory XML = xmlFactory(true);
    /** Moon+'s {@code Epub.getDocument}: a default, not namespace-aware parser (used for the nav, which only it reads). */
    private static final DocumentBuilderFactory PLAIN_XML = xmlFactory(false);
    /** The order Moon+ keeps a book's files in: by folder, then by name whatever its case. */
    private static final Comparator<String> MOON_FILE_ORDER =
            Comparator.comparing(EpubPackage::dirname).thenComparing(n -> n.toLowerCase(Locale.ROOT));

    private final BookFiles files;
    private final boolean mobi;
    private final String opfDir;
    private final List<SpineItem> spine;
    private final @Nullable List<NavPoint> navPoints;
    private final boolean moonNavDocument;
    private final @Nullable String ncxEntry;
    private final @Nullable String moonNcx;
    private final int moonNavPoints;
    private final boolean irregularNcx;
    private final List<NavTocEntry> navTocEntries;
    private final boolean navUnreadable;
    private final boolean navTruncated;
    private final Map<Integer, String> printPageNames;

    private EpubPackage(BookFiles files, boolean mobi, String opfDir, List<SpineItem> spine, @Nullable List<NavPoint> navPoints,
                        boolean moonNavDocument, @Nullable String ncxEntry, @Nullable String moonNcx, int moonNavPoints,
                        boolean irregularNcx, NavRead nav) {
        this.files = files;
        this.mobi = mobi;
        this.opfDir = opfDir;
        this.spine = spine;
        this.navPoints = navPoints;
        this.moonNavDocument = moonNavDocument;
        this.ncxEntry = ncxEntry;
        this.moonNcx = moonNcx;
        this.moonNavPoints = moonNavPoints;
        this.irregularNcx = irregularNcx;
        this.navTocEntries = nav.entries();
        this.navUnreadable = nav.unreadable();
        this.navTruncated = nav.truncated();
        this.printPageNames = nav.printPageNames();
    }

    /**
     * Reads the package structure of the EPUB at {@code file}; spine content is read from the file on demand.
     *
     * @throws EpubContentException when the zip, the container or the package document can't be read
     */
    public static EpubPackage read(Path file) {
        try {
            BookFiles files = ZipBookFiles.of(file);
            return read(files, findOpfPath(files), false);
        } catch (IOException | SAXException e) {
            throw unreadable(file.getFileName(), e);
        }
    }

    /**
     * The package structure of what Moon+'s library makes of a MOBI-family book.
     *
     * @param opfPath the name of the package document
     * @throws EpubContentException when the package document can't be read
     */
    public static EpubPackage ofMobi(BookFiles files, String opfPath) {
        try {
            return read(files, opfPath, true);
        } catch (IOException | SAXException e) {
            throw unreadable(files, e);
        }
    }

    /** One without any files. */
    static EpubPackage empty() {
        return new EpubPackage(new NoFiles(), false, "", List.of(), null, false, null, null, 0, false, NavRead.NONE);
    }

    private record NoFiles() implements BookFiles {

        @Override
        public List<String> names() {
            return List.of();
        }

        @Override
        public byte[] read(String name) throws IOException {
            throw new NoSuchFileException(name);
        }

        @Override
        public long size(String name) {
            return 0;
        }

        @Override
        public long bookSize() {
            return 0;
        }
    }

    private static EpubContentException unreadable(Object book, Exception e) {
        return new EpubContentException("failed to parse EPUB structure of " + book + ": " + e.getMessage(), e);
    }

    private static EpubPackage read(BookFiles files, String opfPath, boolean mobi) throws IOException, SAXException {
        String opfDir = dirname(opfPath);
        byte[] opfBytes = readEntry(files, opfPath);
        Document opf = parseXml(opfBytes);
        List<String> names = files.names();
        List<SpineItem> spine = parseSpine(opf, href -> entryPath(files, opfDir, href), path -> entrySize(files, path));
        String ncxHref = findNcxHref(opf);
        String ncx = ncxHref == null ? null : findEntry(files, resolveRelative(opfDir, ncxHref));
        NcxRead read = ncx == null ? new NcxRead(null, false) : readNcx(files.read(ncx));
        String nav = moonNavEntry(new String(opfBytes, StandardCharsets.UTF_8), names);
        String moonNcx = moonNcxEntry(names);
        int moonNavPoints = moonNcx == null ? 0 : countNavPointTags(files.read(moonNcx));
        return new EpubPackage(files, mobi, opfDir, spine, read.navPoints(), nav != null, ncx, moonNcx, moonNavPoints,
                read.irregular(), nav == null ? NavRead.NONE : readNavToc(files.read(nav), names));
    }

    /** Whether it is what Moon+ makes of a MOBI-family book, which it treats a bit differently from an EPUB. */
    boolean isMobi() {
        return mobi;
    }

    /** The package document's folder in the zip ({@code ""} when it sits at the root). */
    public String opfDir() {
        return opfDir;
    }

    /** Spine items in reading order, as manifest hrefs (relative to {@link #opfDir()}). */
    public List<String> spineHrefs() {
        return spine.stream().map(SpineItem::href).toList();
    }

    public int spineLength() {
        return spine.size();
    }

    /**
     * @throws EpubContentException when {@code spineIndex} is out of range
     */
    public String spineHref(int spineIndex) {
        return spineItem(spineIndex).href();
    }

    private SpineItem spineItem(int spineIndex) {
        if (spineIndex < 0 || spineIndex >= spine.size()) {
            throw new EpubContentException("spine index " + spineIndex + " out of range (spine has " + spine.size() + " items)");
        }
        return spine.get(spineIndex);
    }

    /**
     * The spine item's path from the zip root, the form Grimmory stores in its EPUB progress ({@code OEBPS/Text/021.html}
     * where the manifest says {@code Text/021.html}). A percent-encoded href or one with {@code ../} is resolved, as in
     * Grimmory's reader, unless the zip has a file by the name as it is written; readsync only knows that one.
     */
    public String spinePath(int spineIndex) {
        return spineItem(spineIndex).path();
    }

    /** The spine item's media type as the manifest gives it, if it does. */
    Optional<String> spineMediaType(int spineIndex) {
        return Optional.ofNullable(spineItem(spineIndex).mediaType());
    }

    /**
     * An EPUB CFI's steps from the package document to the spine item ({@code /6/8}), counted in the package document as
     * it is: {@code <spine>} is its third element in a regular one.
     */
    public String spineCfi(int spineIndex) {
        return spineItem(spineIndex).cfi();
    }

    /**
     * What the spine item counts for in the reader's percentage: the size of its file, unpacked, and nothing for one outside
     * the reading order or missing from the zip ({@code progress.js}, {@code SectionProgress}).
     */
    long spineSize(int spineIndex) {
        return spineItem(spineIndex).size();
    }

    /**
     * The spine item's (X)HTML, decoded as UTF-8 (a byte-order mark stays in the text, as in readsync).
     *
     * @throws EpubContentException when the index is out of range, the entry is missing or it isn't UTF-8
     */
    public String spineContent(int spineIndex) {
        String path = spinePath(spineIndex);
        byte[] bytes;
        try {
            bytes = readEntry(files, path);
        } catch (IOException e) {
            throw new EpubContentException("failed to read spine content " + path + ": " + e.getMessage(), e);
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException e) {
            throw new EpubContentException("spine content " + path + " is not valid UTF-8", e);
        }
    }

    /** The NCX's navPoints in document order, or empty when the book has no usable NCX. */
    public Optional<List<NavPoint>> navPoints() {
        return Optional.ofNullable(navPoints);
    }

    /** Whether Moon+'s chapter index is an ordinal into the NCX (more than one navPoint) rather than a spine index. */
    public boolean ncxTrusted() {
        return navPoints != null && navPoints.size() > 1;
    }

    /**
     * Whether Moon+ finds an EPUB 3 navigation document ({@code Epub.getTocFilenameEpub3}: the literal text
     * {@code properties="nav"} in the package document, that tag's {@code href}, a file in the zip). Moon+ reads its
     * chapter list from it when there is no NCX, or when the nav lists at least as many entries as the NCX
     * ({@code Epub.getChapters}); readsync, and so {@link #navPoints()}, reads the NCX only.
     */
    public boolean hasMoonNavDocument() {
        return moonNavDocument;
    }

    /**
     * Whether Moon+ would read a different NCX than this package does ({@link #navPoints()} follows the OPF, as
     * readsync does), or none can be told: a zip with {@code .ncx} files but no single one Moon+ would pick.
     */
    public boolean moonReadsAnotherNcx() {
        boolean anyNcx = files.names().stream().anyMatch(EpubPackage::isNcxName);
        return anyNcx ? !Objects.equals(moonNcx, ncxEntry) : ncxEntry != null;
    }

    /**
     * How many {@code navPoint} start tags the NCX Moon+ picks holds, counted by name as Moon+'s {@code addNCXChapters}
     * matches them (any prefix, any case, no namespace check). More than one there while {@link #ncxTrusted()} is
     * false means Moon+ numbers by an NCX that readsync doesn't read.
     */
    public int moonNcxNavPoints() {
        return moonNavPoints;
    }

    /**
     * Whether the NCX has a shape Moon+'s {@code addNCXChapters} reads differently from readsync's walk: a navPoint
     * nested in some other element (Moon+ only follows {@code navMap → navPoint → navPoint}), a navPoint with several
     * {@code content}s or whose {@code content} has other attributes but no {@code src} (Moon+ falls back to them),
     * or a {@code src} whose {@code %23} Moon+ decodes into a {@code #} before splitting off the id.
     */
    public boolean hasIrregularNcx() {
        return irregularNcx;
    }

    /**
     * One table-of-contents entry of the EPUB 3 nav as Moon+ reads it.
     *
     * @param target {@link #tocEntry}'s {@code file#fragment}
     * @param depth  how many {@code ol}s it is nested in below the top one
     * @param label  the first child of its {@code a} (or {@code ""}), line breaks removed and trimmed
     */
    public record NavTocEntry(String target, int depth, String label) {
    }

    /**
     * The EPUB 3 nav document's table of contents as Moon+ reads it ({@code Epub.getChaptersFromToc} for a nav,
     * {@code addEpub3NCXChapters}): the {@code nav} whose {@code epub:type} has {@code toc} (the first when there is
     * only one, or when a {@code nav} before it has no {@code epub:type}), its {@code ol}/{@code li}/{@code a} tree in
     * document order, entries whose file is in the zip and whose {@code a} has no children or starts with text. Empty
     * without a nav document Moon+ finds and can parse.
     */
    public List<NavTocEntry> navTocEntries() {
        return navTocEntries;
    }

    /**
     * Whether the nav document Moon+ finds doesn't parse here. Moon+ may still read it: Android's parser accepts other
     * input than this one, and {@code Epub.getDocument} parses a file again with bare {@code &}s escaped. Its entries
     * are then unknown ({@link #navTocEntries()} is empty).
     */
    public boolean navUnreadable() {
        return navUnreadable;
    }

    /**
     * Whether an {@code a} without {@code href} cut the nav read short: Moon+'s exception there also skips its
     * {@code treeTOC} pass, so a nav that still wins would carry nesting this port doesn't reproduce.
     */
    public boolean navTruncated() {
        return navTruncated;
    }

    /**
     * What Moon+ calls the pages of the printed book, by the first number in their names: from the nav's {@code page-list}
     * ({@code Epub.pages}), which it reads even when it takes the chapters from the NCX.
     */
    Map<Integer, String> printPageNames() {
        return printPageNames;
    }

    /** A nav's entries; whether it failed to parse; whether an {@code a} without {@code href} ended the read; its printed pages. */
    private record NavRead(List<NavTocEntry> entries, boolean unreadable, boolean truncated, Map<Integer, String> printPageNames) {

        static final NavRead NONE = new NavRead(List.of(), false, false, Map.of());
    }

    /**
     * An NCX or nav target: the file's base name, then {@code #} and the fragment when the href has a {@code #} (even
     * an empty one, which Moon+ reads as an empty id), both percent-decoded.
     */
    static String tocEntry(String href, @Nullable String fragment) {
        return target(baseName(percentDecode(href)), fragment == null ? null : percentDecode(fragment));
    }

    private static String target(String file, @Nullable String fragment) {
        return fragment == null ? file : file + "#" + fragment;
    }

    /** {@code Epub.getTocFilenameEpub3}: the entry named by the tag holding the literal {@code properties="nav"}. */
    private static @Nullable String moonNavEntry(String opf, List<String> names) {
        int at = opf.indexOf("properties=\"nav\"");
        int tagStart = at < 0 ? -1 : opf.lastIndexOf('<', at);
        int tagEnd = at < 0 ? -1 : opf.indexOf('>', at);
        if (tagStart < 0 || tagEnd < 0) {
            return null;
        }
        String tag = opf.substring(tagStart, tagEnd);
        // The offsets (+7 to find the closing quote, +6 to start the value) are Moon+'s, quirks included.
        int hrefAt = tag.indexOf("href=\"");
        int hrefEnd = hrefAt < 0 ? -1 : tag.indexOf('"', hrefAt + 7);
        if (hrefEnd < 0) {
            return null;
        }
        return navFileEntry(names, tag.substring(hrefAt + 6, hrefEnd));
    }

    /**
     * How {@code getTocFilenameEpub3} finds a file (never relative to the package document): the zip's only entry with
     * the href's base name (case-sensitive; {@code getPureFilenameCache} drops names that occur twice); else the last
     * entry, in Moon+'s file order (folder, then lower-cased name), whose path ends with the href as written; else,
     * for an href with a folder, the last entry with its base name.
     */
    private static @Nullable String navFileEntry(List<String> names, String href) {
        String base = baseName(href);
        List<String> sameBase = names.stream().filter(n -> baseName(n).equals(base)).toList();
        if (sameBase.size() == 1) {
            return sameBase.getFirst();
        }
        List<String> ordered = names.stream()
                .sorted(MOON_FILE_ORDER)
                .toList()
                .reversed();
        for (String name : ordered) {
            if (name.endsWith(href)) {
                return name;
            }
        }
        if (href.contains("/")) {
            for (String name : ordered) {
                if (name.equals(base) || name.endsWith("/" + base)) {
                    return name;
                }
            }
        }
        return null;
    }

    private static NavRead readNavToc(byte[] document, List<String> names) throws IOException {
        Document nav;
        try {
            nav = parseXml(document, PLAIN_XML);
        } catch (SAXException e) {
            return new NavRead(List.of(), true, false, Map.of());
        }
        NodeList navs = nav.getElementsByTagName("nav");
        if (navs.getLength() == 0) {
            return NavRead.NONE;
        }
        Element toc = navs.getLength() > 1 ? navOfType(navs, "toc") : null;
        List<NavTocEntry> entries = new ArrayList<>();
        boolean truncated = !readNav(toc != null ? toc : (Element) navs.item(0), names, entries);
        List<NavTocEntry> pages = new ArrayList<>();
        Element pageList = truncated ? null : navOfType(navs, "page-list");
        if (pageList != null) {
            readNav(pageList, names, pages);
        }
        Map<Integer, String> pageNames = new HashMap<>();
        pages.forEach(page -> pageNames.putIfAbsent(MoonCssStyle.wholeNumber(page.label()), page.label()));
        return new NavRead(List.copyOf(entries), false, truncated, Map.copyOf(pageNames));
    }

    /** The first {@code nav} whose {@code epub:type} has {@code type}; none when one before it has no {@code epub:type}, as Moon+ fails there. */
    private static @Nullable Element navOfType(NodeList navs, String type) {
        for (int i = 0; i < navs.getLength(); i++) {
            Element nav = (Element) navs.item(i);
            if (!nav.hasAttribute("epub:type")) {
                return null;
            }
            if (nav.getAttribute("epub:type").contains(type)) {
                return nav;
            }
        }
        return null;
    }

    /** False as {@link #navListItems}. */
    private static boolean readNav(Element nav, List<String> zipNames, List<NavTocEntry> entries) {
        for (Node ol = nav.getFirstChild(); ol != null; ol = ol.getNextSibling()) {
            if ("ol".equals(ol.getNodeName()) && !navListItems(ol, 0, zipNames, entries)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Reads one {@code ol} into {@code entries}; false once an {@code a} without {@code href} ends the read (Moon+'s
     * {@code getNamedItem("href").getNodeValue()} throws there, and {@code getChaptersFromToc} keeps what it had).
     */
    private static boolean navListItems(Node ol, int depth, List<String> zipNames, List<NavTocEntry> entries) {
        for (Node li = ol.getFirstChild(); li != null; li = li.getNextSibling()) {
            if (!"li".equals(li.getNodeName())) {
                continue;
            }
            for (Node child = li.getFirstChild(); child != null; child = child.getNextSibling()) {
                if ("a".equals(child.getNodeName()) && child instanceof Element a) {
                    if (!a.hasAttribute("href")) {
                        return false;
                    }
                    String src = percentDecode(a.getAttribute("href"));
                    String label = a.getFirstChild() == null ? "" : a.getFirstChild().getNodeValue();
                    int hash = src.indexOf('#');
                    String file = baseName(hash < 0 ? src : src.substring(0, hash));
                    if (label != null && hasFileNamed(zipNames, file)) {
                        entries.add(new NavTocEntry(target(file, hash < 0 ? null : src.substring(hash + 1)), depth,
                                normalizedLabel(label)));
                    }
                } else if ("ol".equals(child.getNodeName()) && !navListItems(child, depth + 1, zipNames, entries)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * The NCX Moon+ reads ({@code Epub.getTocFilename}), by file name: the zip's only entry named {@code toc.ncx};
     * else its only entry ending in {@code toc.ncx}, ignoring case; else its only {@code .ncx}. Null when there is none,
     * or several tie (Moon+'s pick then depends on its sorted file list).
     */

    private static @Nullable String moonNcxEntry(List<String> names) {
        List<String> exact = names.stream().filter(n -> baseName(n).equals("toc.ncx")).toList();
        if (exact.size() == 1) {
            return exact.getFirst();
        }
        if (!exact.isEmpty()) {
            return null;
        }
        List<String> toc = names.stream().filter(n -> n.toLowerCase(Locale.ROOT).endsWith("toc.ncx")).toList();
        if (!toc.isEmpty()) {
            return toc.size() == 1 ? toc.getFirst() : null;
        }
        List<String> ncx = names.stream().filter(EpubPackage::isNcxName).toList();
        return ncx.size() == 1 ? ncx.getFirst() : null;
    }

    private static boolean isNcxName(String name) {
        return name.toLowerCase(Locale.ROOT).endsWith(".ncx");
    }

    private static int countNavPointTags(byte[] ncx) {
        String text = new String(ncx, StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
        return (int) NAV_POINT_TAG.matcher(text).results().count();
    }

    /** Whether some zip entry has this base name, in any folder. */
    private static boolean hasFileNamed(List<String> names, String baseName) {
        return !baseName.isEmpty() && names.stream().anyMatch(n -> n.equals(baseName) || n.endsWith("/" + baseName));
    }

    /** The part after the last {@code /} ({@code T.getFilename}). */
    static String baseName(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    /**
     * The file Moon+ reads for a name in the book ({@code Epub.getSingleFileText}): the only entry with that file name,
     * in any folder; else the first (by folder, then name) whose path ends in the given one, ignoring case; else the
     * same with the file name alone.
     */
    Optional<byte[]> moonFile(String href) {
        String name = singleFileEntry(percentDecode(href));
        if (name == null && href.contains("/")) {
            name = singleFileEntry(baseName(percentDecode(href)));
        }
        if (name == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(files.read(name));
        } catch (IOException e) {
            throw new EpubContentException("failed to read " + name + " in " + files + ": " + e.getMessage(), e);
        }
    }

    /**
     * Every file with this name's last part, in any folder, ignoring case: what an image's {@code src} can be to Moon+
     * ({@code Epub.getImageFile} resolves it against the chapter open at the time).
     */
    List<byte[]> filesNamed(String baseName) {
        String decoded = baseName(percentDecode(baseName));
        List<String> names = files.names().stream()
                .filter(n -> baseName(n).equalsIgnoreCase(baseName) || baseName(n).equalsIgnoreCase(decoded)).toList();
        List<byte[]> found = new ArrayList<>();
        try {
            for (String name : names) {
                found.add(files.read(name));
            }
        } catch (IOException e) {
            throw new EpubContentException("failed to read " + baseName + " in " + files + ": " + e.getMessage(), e);
        }
        return found;
    }

    private @Nullable String singleFileEntry(String path) {
        List<String> sameName = files.names().stream().filter(n -> !n.endsWith("/") && baseName(n).equals(baseName(path))).toList();
        if (sameName.size() == 1) {
            return sameName.getFirst();
        }
        String lower = path.toLowerCase(Locale.ROOT);
        return files.names().stream()
                .filter(n -> n.toLowerCase(Locale.ROOT).equals(lower) || n.toLowerCase(Locale.ROOT).endsWith("/" + lower))
                .min(MOON_FILE_ORDER)
                .orElse(null);
    }

    /** The book's size in bytes (Moon+ decides some chapter handling by it). */
    public long fileSize() {
        try {
            return files.bookSize();
        } catch (IOException e) {
            throw new EpubContentException("can't read the size of " + files, e);
        }
    }

    /**
     * Whether the zip holds a file with this href's file name, in any folder: how Moon+ finds a navPoint's file
     * ({@code Epub.getChapter}, by file name first), so it keeps navPoints into files outside the spine.
     */
    public boolean containsFile(String href) {
        String decoded = percentDecode(href);
        String name = baseName(decoded);
        return hasFileNamed(files.names(), name);
    }

    /** The spine index of an NCX href (fragment already removed), comparing both sides percent-decoded. */
    public OptionalInt ncxSpineIndex(String href) {
        String decoded = percentDecode(href);
        for (int i = 0; i < spine.size(); i++) {
            if (percentDecode(spine.get(i).href()).equals(decoded)) {
                return OptionalInt.of(i);
            }
        }
        return OptionalInt.empty();
    }

    private static String findOpfPath(BookFiles files) throws IOException, SAXException {
        Document container = parseXml(readEntry(files, "META-INF/container.xml"));
        Element rootfile = firstDescendant(container.getDocumentElement(), CONTAINER_NS, "rootfile");
        if (rootfile == null) {
            throw new EpubContentException("META-INF/container.xml has no <rootfile> element");
        }
        String fullPath = rootfile.getAttribute("full-path");
        if (fullPath.isEmpty()) {
            throw new EpubContentException("META-INF/container.xml's <rootfile> is missing full-path");
        }
        return fullPath;
    }

    private record SpineItem(String href, String path, @Nullable String mediaType, String cfi, long size) {
    }

    private static List<SpineItem> parseSpine(Document opf, UnaryOperator<String> pathOf, ToLongFunction<String> sizeOf) {
        Element root = opf.getDocumentElement();
        Element manifest = firstChild(root, OPF_NS, "manifest");
        Element spine = firstChild(root, OPF_NS, "spine");
        if (manifest == null || spine == null) {
            throw new EpubContentException("OPF package document is missing <manifest> or <spine>");
        }
        Map<String, Element> idToItem = new LinkedHashMap<>();
        for (Element item : children(manifest, OPF_NS, "item")) {
            String id = attribute(item, "id");
            String href = attribute(item, "href");
            if (id != null && !id.isEmpty() && href != null && !href.isEmpty()) {
                idToItem.put(id, item);
            }
        }
        List<SpineItem> items = new ArrayList<>();
        for (Element itemref : children(spine, OPF_NS, "itemref")) {
            String idref = attribute(itemref, "idref");
            if (idref == null || idref.isEmpty()) {
                continue;
            }
            Element item = idToItem.get(idref);
            if (item == null) {
                throw new EpubContentException("spine itemref idref='" + idref + "' has no matching manifest item");
            }
            String href = item.getAttribute("href");
            String path = pathOf.apply(href);
            items.add(new SpineItem(href, path, attribute(item, "media-type"), cfiStep(spine) + cfiStep(itemref),
                    "no".equals(attribute(itemref, "linear")) ? 0 : sizeOf.applyAsLong(path)));
        }
        return List.copyOf(items);
    }

    private static String cfiStep(Element element) {
        int elementsBefore = 0;
        for (Node n = element.getPreviousSibling(); n != null; n = n.getPreviousSibling()) {
            elementsBefore += n instanceof Element ? 1 : 0;
        }
        return "/" + 2 * (elementsBefore + 1);
    }

    private static @Nullable String findNcxHref(Document opf) {
        Element root = opf.getDocumentElement();
        Element manifest = firstChild(root, OPF_NS, "manifest");
        if (manifest == null) {
            return null;
        }
        // Like readsync's dict comprehension: keyed by id (absent id is a key too), the last item wins, the first
        // occurrence keeps its place.
        Map<@Nullable String, Element> idToItem = new LinkedHashMap<>();
        for (Element item : children(manifest, OPF_NS, "item")) {
            idToItem.put(attribute(item, "id"), item);
        }
        Element spine = firstChild(root, OPF_NS, "spine");
        if (spine != null) {
            String tocId = attribute(spine, "toc");
            Element item = tocId == null || tocId.isEmpty() ? null : idToItem.get(tocId);
            String href = item == null ? null : attribute(item, "href");
            if (href != null && !href.isEmpty()) {
                return href;
            }
        }
        for (Element item : idToItem.values()) {
            String href = attribute(item, "href");
            if (NCX_MEDIA_TYPE.equals(attribute(item, "media-type")) && href != null && !href.isEmpty()) {
                return href;
            }
        }
        return null;
    }

    /** The navPoints (null without a usable NCX) and whether Moon+ would read the NCX differently. */
    private record NcxRead(@Nullable List<NavPoint> navPoints, boolean irregular) {
    }

    private static NcxRead readNcx(byte[] document) throws IOException {
        Document ncx;
        try {
            ncx = parseXml(document);
        } catch (SAXException e) {
            return new NcxRead(null, false);
        }
        Element navMap = firstChild(ncx.getDocumentElement(), NCX_NS, "navMap");
        if (navMap == null) {
            return new NcxRead(null, false);
        }
        List<NavPoint> entries = new ArrayList<>();
        boolean irregular = false;
        for (Element navPoint : descendants(navMap, NCX_NS, "navPoint")) {
            Node parent = navPoint.getParentNode();
            irregular |= parent != navMap && !is(parent, NCX_NS, "navPoint");
            Element content = firstChild(navPoint, NCX_NS, "content");
            String src = content == null ? null : attribute(content, "src");
            // getCFilename falls back to the last other attribute, and addNCXChapters to a later content element.
            irregular |= children(navPoint, NCX_NS, "content").size() > 1;
            if (src == null || src.isEmpty()) {
                irregular |= content != null && content.getAttributes().getLength() > (src == null ? 0 : 1);
                continue;
            }
            irregular |= src.toLowerCase(Locale.ROOT).contains("%23");
            int hash = src.indexOf('#');
            String href = hash < 0 ? src : src.substring(0, hash);
            String fragment = hash < 0 || hash == src.length() - 1 ? null : src.substring(hash + 1);
            String label = moonLabel(navPoint);
            entries.add(new NavPoint(pythonInt(attribute(navPoint, "playOrder")), href, fragment,
                    depth(navPoint, navMap), normalizedLabel(label), hash == src.length() - 1, label == null));
        }
        return new NcxRead(entries.isEmpty() ? null : List.copyOf(entries), irregular);
    }

    /**
     * {@code Epub.getChapter}'s label: line breaks removed, trimmed, and a long one cut ({@code BaseEBook.Chapter}'s
     * constructor); {@code ""} for none.
     */
    private static String normalizedLabel(@Nullable String label) {
        String name = label == null ? "" : label.replace("\n", "").replace("\r", "").trim();
        return name.length() > LONGEST_LABEL ? name.substring(0, CUT_LABEL) + "..." : name;
    }

    /**
     * Moon+'s label for a navPoint ({@code addNCXChapters}, {@code getCName}): {@code ""} without a {@code navLabel};
     * else, from the first {@code navLabel} that gives one, the value of the first child of its first {@code text}
     * that has a child. Null when every {@code navLabel} gives none: Moon+ then skips the navPoint.
     */
    private static @Nullable String moonLabel(Element navPoint) {
        String name = "";
        for (Element navLabel : children(navPoint, NCX_NS, "navLabel")) {
            if (name != null && !name.isEmpty()) {
                break;
            }
            name = null;
            for (Element text : children(navLabel, NCX_NS, "text")) {
                if (text.getFirstChild() != null) {
                    name = text.getFirstChild().getNodeValue();
                    break;
                }
            }
        }
        return name;
    }

    private static int depth(Element navPoint, Element navMap) {
        int depth = 0;
        for (Node n = navPoint.getParentNode(); n != null && n != navMap; n = n.getParentNode()) {
            if (is(n, NCX_NS, "navPoint")) {
                depth++;
            }
        }
        return depth;
    }

    private static @Nullable BigInteger pythonInt(@Nullable String value) {
        if (value == null) {
            return null;
        }
        Matcher m = PYTHON_INT.matcher(value.strip());
        if (!m.matches()) {
            return null;
        }
        StringBuilder digits = new StringBuilder(m.group(1));
        m.group(2).codePoints().filter(cp -> cp != '_').forEach(cp -> digits.append(Character.digit(cp, 10)));
        return new BigInteger(digits.toString());
    }

    /**
     * {@code urllib.parse.unquote}: {@code %XX} sequences decode as UTF-8 (invalid bytes become U+FFFD), each run of
     * ASCII characters on its own; everything else, {@code +} included, is kept.
     */
    static String percentDecode(String value) {
        if (value.indexOf('%') < 0) {
            return value;
        }
        StringBuilder out = new StringBuilder(value.length());
        int i = 0;
        while (i < value.length()) {
            if (value.charAt(i) > 0x7f) {
                out.append(value.charAt(i++));
                continue;
            }
            ByteArrayOutputStream run = new ByteArrayOutputStream();
            while (i < value.length() && value.charAt(i) <= 0x7f) {
                char c = value.charAt(i);
                if (c == '%' && i + 2 < value.length() && isHex(value.charAt(i + 1)) && isHex(value.charAt(i + 2))) {
                    run.write(Integer.parseInt(value.substring(i + 1, i + 3), 16));
                    i += 3;
                } else {
                    run.write(c);
                    i++;
                }
            }
            out.append(StandardCharsets.UTF_8.decode(ByteBuffer.wrap(run.toByteArray())));
        }
        return out.toString();
    }

    private static boolean isHex(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    static String dirname(String path) {
        int slash = path.lastIndexOf('/');
        return slash >= 0 ? path.substring(0, slash) : "";
    }

    private static String resolveRelative(String baseDir, String href) {
        return baseDir.isEmpty() ? href : baseDir + "/" + href;
    }

    private static String entryPath(BookFiles files, String baseDir, String href) {
        String written = resolveRelative(baseDir, href);
        if (findEntry(files, written) != null) {
            return written;
        }
        Deque<String> folders = new ArrayDeque<>();
        for (String name : percentDecode(written).split("/")) {
            if (name.equals("..")) {
                folders.pollLast();
            } else if (!name.equals(".")) {
                folders.addLast(name);
            }
        }
        String resolved = String.join("/", folders);
        return findEntry(files, resolved) != null ? resolved : written;
    }

    /** Exact name first (a folder also without its slash), then the first entry whose name matches ignoring case. */
    private static @Nullable String findEntry(BookFiles files, String path) {
        List<String> names = files.names();
        for (String exact : List.of(path, path + "/")) {
            if (names.contains(exact)) {
                return exact;
            }
        }
        String lower = path.toLowerCase(Locale.ROOT);
        return names.stream().filter(name -> name.toLowerCase(Locale.ROOT).equals(lower)).findFirst().orElse(null);
    }

    private static long entrySize(BookFiles files, String path) {
        String entry = findEntry(files, path);
        return entry == null ? 0 : files.size(entry);
    }

    private static byte[] readEntry(BookFiles files, String path) throws IOException {
        String entry = findEntry(files, path);
        if (entry == null) {
            throw new MissingEntryException(path);
        }
        return files.read(entry);
    }

    private static Document parseXml(byte[] xml) throws IOException, SAXException {
        return parseXml(xml, XML);
    }

    private static Document parseXml(byte[] xml, DocumentBuilderFactory factory) throws IOException, SAXException {
        try {
            return factory.newDocumentBuilder().parse(new ByteArrayInputStream(xml));
        } catch (ParserConfigurationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static DocumentBuilderFactory xmlFactory(boolean namespaceAware) {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(namespaceAware);
        try {
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        } catch (ParserConfigurationException e) {
            throw new IllegalStateException("XML parser lacks a required security feature", e);
        }
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        return factory;
    }

    private static @Nullable String attribute(Element element, String name) {
        return element.hasAttribute(name) ? element.getAttribute(name) : null;
    }

    private static boolean is(Node node, String ns, String localName) {
        return node instanceof Element && ns.equals(node.getNamespaceURI()) && localName.equals(node.getLocalName());
    }

    /** ElementTree's {@code find("{ns}name")}: the first direct child. */
    private static @Nullable Element firstChild(Element parent, String ns, String localName) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (is(n, ns, localName)) {
                return (Element) n;
            }
        }
        return null;
    }

    /** ElementTree's {@code findall("{ns}name")}: direct children. */
    private static List<Element> children(Element parent, String ns, String localName) {
        List<Element> found = new ArrayList<>();
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (is(n, ns, localName)) {
                found.add((Element) n);
            }
        }
        return found;
    }

    /** ElementTree's {@code findall(".//{ns}name")}: every descendant, in document order. */
    private static List<Element> descendants(Element root, String ns, String localName) {
        List<Element> found = new ArrayList<>();
        collect(root, ns, localName, found);
        return found;
    }

    private static void collect(Element parent, String ns, String localName, List<Element> found) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element child) {
                if (is(child, ns, localName)) {
                    found.add(child);
                }
                collect(child, ns, localName, found);
            }
        }
    }

    private static @Nullable Element firstDescendant(Element root, String ns, String localName) {
        List<Element> all = descendants(root, ns, localName);
        return all.isEmpty() ? null : all.getFirst();
    }

    /** A zip entry that doesn't exist (readsync's {@code KeyError}). */
    private static final class MissingEntryException extends EpubContentException {
        MissingEntryException(String path) {
            super("no zip entry " + path);
        }
    }
}
