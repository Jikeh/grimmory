package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.epub.MoonChapterAssembly.ChapterHtml;
import org.jsoup.nodes.Element;
import org.jspecify.annotations.Nullable;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What Moon+ looks up in the book while it renders one chapter: the stylesheets of the chapter's files
 * ({@code Epub.getCSS}) and the size of its images ({@code HtmlToSpannedConverter.startImg}).
 *
 * <p>Not thread-safe.
 */
final class MoonChapterResources implements MoonRender.Resources {

    /**
     * An image wider than a third of the page gets its own line. Pages are a phone's or a tablet's, upright or on their
     * side, with one page or two, and images are scaled by the screen's density, so only widths (in the file's pixels)
     * clear of them are certain. The one exception: on some phones held sideways an image of 500 to 540 pixels stays in
     * its line. It counts as wide all the same, as it is upright (the device fixtures have one).
     */
    private static final int WIDE_IMAGE = 500;
    private static final int NARROW_IMAGE = 85;
    /**
     * {@code A.zoomImageRate}: an image this many times as tall as wide may be shrunk to the page's height (with two
     * pages side by side) or, when it is taller than the page, enlarged to its width.
     */
    private static final int TALL_IMAGE = 2;
    /** Lower than any page. */
    private static final int LOW_IMAGE = 500;
    private static final int WIDE_PERCENT = 40;
    private static final int NARROW_PERCENT = 25;
    /** A {@code height} of so many percent of the page's width may be at most one line's, which scales the image to it. */
    private static final int LINE_HEIGHT_PERCENT = 20;
    /** What {@code T.string2Int} reads. */
    private static final Pattern WHOLE_NUMBER = Pattern.compile("[-0-9][0-9]*");
    /** {@code Epub.getCSS}: a {@code <style>} block of a shorter file counts only when the file has text. */
    private static final int SHORT_FILE = 1500;
    /** {@code Epub.ifHasImageOnly}: a longer chapter is never "an image only". */
    private static final int IMAGE_ONLY_CHAPTER = 600;

    private final EpubPackage epub;
    private final MoonStylesheet stylesheet;
    private final boolean imageOnlyChapter;
    private final Map<String, Optional<ImageSize>> imageSizes = new HashMap<>();

    /** An image's size in its file's pixels. */
    record ImageSize(int width, int height) {
    }

    private MoonChapterResources(EpubPackage epub, MoonStylesheet stylesheet, boolean imageOnlyChapter) {
        this.epub = epub;
        this.stylesheet = stylesheet;
        this.imageOnlyChapter = imageOnlyChapter;
    }

    /**
     * The stylesheets of the files the chapter's text comes from. Moon+ also reads those of the chapter's own file when
     * its title stands in for text whose id isn't found ({@code getChapterTextWithIDTag}, {@code getCSS}); only one that
     * hides or floats a heading would matter there.
     */
    static MoonChapterResources of(ChapterHtml chapter, EpubPackage epub) {
        List<String> links = new ArrayList<>();
        StringBuilder styleBlocks = new StringBuilder();
        String bodyClass = null;
        for (int file : chapter.pieces().stream().filter(p -> !p.synthetic()).map(MappedHtml.Piece::spineIndex).distinct().toList()) {
            String text = epub.spineContent(file);
            String lower = MoonSplit.lowerCaseIfSameLength(text);
            addStylesheetLinks(lower, epub.spinePath(file), links);
            addStyleBlock(lower, styleBlocks);
            String declared = bodyClass(lower);
            bodyClass = declared != null ? declared : bodyClass; // the last file with one wins
        }
        MoonStylesheet stylesheet = new MoonStylesheet(bodyClass);
        List<String> read = new ArrayList<>();
        for (String link : links) {
            if (!listed(link, read)) {
                read.add(link);
                String css = text(epub, link);
                if (css != null) {
                    stylesheet.add(withImports(css, epub, read));
                }
            }
        }
        if (!styleBlocks.isEmpty()) {
            stylesheet.add(styleBlocks.toString());
        }
        return new MoonChapterResources(epub, stylesheet, isImageOnly(chapter.html()));
    }

    @Override
    public @Nullable MoonCssStyle style(String tag, Element element, List<String> openTags,
                                        List<@Nullable String> openClasses) {
        MoonCssStyle style = stylesheet.resolve(tag, MoonRender.attribute(element, "id"),
                MoonRender.attribute(element, "class"), openTags, openClasses);
        if (element.hasAttr("style")) {
            return style.with(element.attr("style"));
        }
        return stylesheet.isEmpty() ? null : style;
    }

    @Override
    public MoonRender.ImageLine imageLine(MoonRender.Image image) {
        if (imageOnlyChapter) {
            return MoonRender.ImageLine.SHARED;
        }
        return imageLine(image, () -> imageSizes.computeIfAbsent(EpubPackage.baseName(image.source()), this::imageSize));
    }

    @Override
    public boolean imageOnlyChapter() {
        return imageOnlyChapter;
    }

    /** {@code startImg}, outside a chapter that is an image only. */
    static MoonRender.ImageLine imageLine(MoonRender.Image image, Supplier<Optional<ImageSize>> imageSize) {
        MoonCssStyle style = image.style();
        if (style.displays("block")) {
            return MoonRender.ImageLine.OWN;
        }
        if (image.lineHeight() || style.displays("inline") || style.displays("inline-block")) {
            return MoonRender.ImageLine.UNKNOWN; // depends on what follows it and on the line height
        }
        if (style.height() != null && !style.height().equals("auto") && !(style.height().endsWith("%")
                && wholeNumber(style.height()) > LINE_HEIGHT_PERCENT)) {
            return MoonRender.ImageLine.UNKNOWN;
        }
        if (style.width() != null && !style.width().equals("auto") && !style.width().endsWith("%")) {
            return MoonRender.ImageLine.UNKNOWN;
        }
        ImageSize pixels = imageSize.get().orElse(null);
        if (pixels == null) {
            return image.unbroken() ? MoonRender.ImageLine.SHARED : MoonRender.ImageLine.UNKNOWN;
        }
        String parentWidth = image.parentWidth();
        if (parentWidth != null && image.parent().displays("block")) {
            return MoonRender.ImageLine.OWN;
        }
        if (image.unbroken()) {
            return MoonRender.ImageLine.SHARED;
        }
        String width = parentWidth != null ? parentWidth : style.width();
        if (width == null || width.equals("auto")) {
            return bySize(pixels);
        }
        if (width.equals("100%")) {
            return MoonRender.ImageLine.OWN;
        }
        int percent = wholeNumber(width);
        if (percent <= 0 || percent >= 100) {
            return bySize(pixels); // Moon+ leaves the image as it is
        }
        return percent >= WIDE_PERCENT ? MoonRender.ImageLine.OWN
                : percent <= NARROW_PERCENT ? MoonRender.ImageLine.SHARED : MoonRender.ImageLine.UNKNOWN;
    }

    private static MoonRender.ImageLine bySize(ImageSize pixels) {
        boolean tall = pixels.height() >= (long) TALL_IMAGE * pixels.width();
        if (pixels.width() >= WIDE_IMAGE && !tall) {
            return MoonRender.ImageLine.OWN;
        }
        return pixels.width() < NARROW_IMAGE && !(tall && pixels.height() >= LOW_IMAGE)
                ? MoonRender.ImageLine.SHARED : MoonRender.ImageLine.UNKNOWN;
    }

    private static int wholeNumber(String size) {
        Matcher number = WHOLE_NUMBER.matcher(size);
        try {
            return number.find() ? Integer.parseInt(number.group()) : 0;
        } catch (NumberFormatException e) { // a lone minus sign, or too long
            return 0;
        }
    }

    /** The size of the image with this file name; unknown when several have it and their sizes don't lead to the same. */
    private Optional<ImageSize> imageSize(String fileName) {
        List<Optional<ImageSize>> sizes = epub.filesNamed(fileName).stream().map(MoonChapterResources::imageSize).toList();
        boolean alike = sizes.stream().allMatch(Optional::isPresent)
                && sizes.stream().map(size -> bySize(size.orElseThrow())).distinct().count() == 1;
        return alike ? sizes.getFirst() : Optional.empty();
    }

    private static Optional<ImageSize> imageSize(byte[] bytes) {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                return Optional.empty();
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in);
                return Optional.of(new ImageSize(reader.getWidth(0), reader.getHeight(0)));
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) { // a broken image: its size is unknown, nothing else depends on it
            return Optional.empty();
        }
    }

    // --- Epub.getCSS ---

    private static void addStylesheetLinks(String html, String path, List<String> links) {
        int from = 0;
        while (true) {
            int at = html.indexOf("rel=\"stylesheet\"", from);
            if (at <= 0) {
                return;
            }
            from = at + 1;
            int start = html.lastIndexOf('<', at);
            int end = html.indexOf('>', at);
            if (start == -1 || end == -1) {
                return;
            }
            String href = attributeIn(html.substring(start, end), "href=\"");
            if (href != null) {
                String folder = path.contains("/") ? path.substring(0, path.lastIndexOf('/') + 1) : "";
                String link = href.contains("/") ? href : folder + href;
                if (!links.contains(link)) {
                    links.add(link);
                }
            }
        }
    }

    /** The file's first {@code <style>} block. */
    private static void addStyleBlock(String html, StringBuilder out) {
        int start = html.indexOf("<style");
        int end = html.indexOf("</style>");
        if (start > 0 && end > start && (html.length() > SHORT_FILE || !MoonSplit.html2Text(body(html)).isEmpty())) {
            out.append(html, html.indexOf(">", start) + 1, end);
        }
    }

    private static @Nullable String bodyClass(String html) {
        int start = html.indexOf("<body");
        int end = start == -1 ? -1 : html.indexOf('>', start);
        if (end == -1) {
            return null;
        }
        String declared = attributeIn(html.substring(start, end), "class=\"");
        int close = html.indexOf("</body");
        return declared != null && close > start && isImageOnly(html.substring(start, close)) ? null : declared;
    }

    private static @Nullable String attributeIn(String tag, String name) {
        int at = tag.indexOf(name);
        int end = at <= 0 ? -1 : tag.indexOf('"', at + name.length());
        return end == -1 ? null : tag.substring(at + name.length(), end);
    }

    private static String body(String html) {
        MoonChapterAssembly.BodyRange body = MoonChapterAssembly.htmlBody(html);
        return html.substring(body.start(), body.end());
    }

    /** {@code getCssText}: every {@code @import}ed stylesheet goes before the text, a later one first. */
    private static String withImports(String css, EpubPackage epub, List<String> read) {
        String out = css;
        for (int at = css.indexOf("@import "); at != -1; at = css.indexOf("@import ", at + 1)) {
            String name = importName(css.substring(at + "@import ".length()));
            if (name == null || listed(name, read)) {
                continue;
            }
            read.add(name);
            String imported = text(epub, name);
            if (imported != null) {
                out = withImports(imported, epub, read) + "\n" + out;
            }
        }
        return out;
    }

    private static @Nullable String importName(String rule) {
        String text = rule.startsWith("url(") ? rule.substring("url(".length()) : rule;
        if (text.isEmpty()) {
            return null;
        }
        char quote = text.charAt(0);
        boolean quoted = quote == '"' || quote == '\'';
        int end = text.indexOf(quoted ? quote : ';', 1);
        return end == -1 ? null : text.substring(quoted ? 1 : 0, end).trim();
    }

    /** {@code fileInList}. */
    private static boolean listed(String name, List<String> names) {
        return names.stream().anyMatch(n -> n.equals(name) || n.endsWith("/" + name) || name.endsWith("/" + n));
    }

    private static @Nullable String text(EpubPackage epub, String name) {
        return epub.moonFile(name).map(bytes -> new String(bytes, StandardCharsets.UTF_8)).orElse(null);
    }

    /** {@code Epub.ifHasImageOnly}, for one image: the whole (short) HTML has no text and a single image with a source. */
    static boolean isImageOnly(String html) {
        if (html.length() >= IMAGE_ONLY_CHAPTER || !html.contains("<im") || MoonSplit.html2Text(html).trim().length() > 1) {
            return false;
        }
        String line = html.replaceAll("[\r\n\t]", "").replaceAll("<div.*?>", "");
        int img = line.indexOf("<img");
        int image = line.indexOf("<image");
        if (img != -1 && image != -1) {
            return false;
        }
        int source = line.indexOf(image == -1 ? " src" : " xlink:href", Math.max(img, image));
        if (source == -1 && image != -1) {
            source = line.indexOf(" href");
        }
        int quote = source == -1 ? -1 : line.indexOf('"', source);
        return quote != -1 && line.indexOf('"', quote + 1) != -1
                && line.indexOf("<img", quote) == -1 && line.indexOf("<image", quote) == -1;
    }
}
