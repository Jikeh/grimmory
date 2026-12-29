package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.epub.ChapterText.Segment;
import org.booklore.service.moonsync.position.epub.EpubCfi.Step;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * EPUB CFIs of one spine file: between an offset in its text ({@link ChapterText}) and the steps to that character in
 * the same tree. A port of readsync's {@code cfi_bridge/lib/cfi.js}, which the differential harness compares it
 * against ({@code epub-cfi}).
 *
 * <p>The steps depend on the tree, so for Grimmory's reader it has to be the reader's ({@link ReaderText}).
 *
 * <p>Six things differ from readsync, which is wrong there:
 * <ul>
 *   <li>A point in the blank after a file's last paragraph is the end of that paragraph. Grimmory's reader finds
 *       nothing to scroll to in readsync's CFI and opens the file at its start.</li>
 *   <li>A step to an element ({@code /4/20}, as Grimmory's reader ends a range when the page ends between two
 *       paragraphs) is the first text in it or after it. readsync gives the start of the file, or its end for a file's
 *       first element.</li>
 *   <li>A step with an id that several elements have is the element at the step's number. readsync goes to the first
 *       with the id.</li>
 *   <li>A text that the tree has in two pieces counts as one, as CFIs have it. readsync miscounts there when it reads a
 *       CFI back.</li>
 *   <li>A {@code =} in an id is escaped ({@link EpubCfi#escape}), as Grimmory's reader does; readsync leaves it.</li>
 *   <li>An offset past the end of the text it is in, or a step to nothing, addresses nothing. readsync gives some place
 *       before it, or fails, depending on what follows. A blank text has no such end: the CFIs readsync wrote for the end
 *       of a file count the blank after {@code </body>} too, which only an HTML parser moves into the body.</li>
 * </ul>
 */
public final class ChapterCfi {

    /** What Moon+ shows as one: also the {@code image} of an SVG drawing. */
    static final Set<String> PICTURES = Set.of("img", "image");

    private final ChapterText text;

    public ChapterCfi(ChapterText text) {
        this.text = text;
    }

    /**
     * The steps to the first character at or after {@code offset} that isn't in blank text: the whitespace between two
     * paragraphs is text too, and Grimmory's reader opens a CFI in there at the start of the file. A blank inside a
     * paragraph stays. With only blank text from there on, it is the end of the last text that isn't. Empty for a file
     * without text. Text that a stylesheet or an attribute hides counts as any other.
     */
    public Optional<String> point(int offset) {
        return Optional.ofNullable(shownFrom(offset)).map(Place::path);
    }

    /**
     * The steps of a range: those both ends share, then each end's own ({@code /4/2,/1:0,/3:12}). Its end is the offset
     * after its last character. Empty for a file without text, or an end before the start.
     *
     * <p>As in readsync, an end after a paragraph's last character is in the blank text after the paragraph. The reader's
     * own selection ends in the paragraph ({@link #selection}): the same place, but another string.
     */
    public Optional<String> range(int start, int end) {
        return end < start ? Optional.empty() : range(place(start), place(end));
    }

    /**
     * As {@link #range}, but ending in the text that has the last character, as the reader does with what someone selects.
     *
     * @param last the offset of the last character, not the one after it
     */
    public Optional<String> selection(int first, int last) {
        Place to = place(last);
        return last < first || to == null ? Optional.empty() : range(place(first), new Place(to.node(), to.offset() + 1));
    }

    private static Optional<String> range(@Nullable Place from, @Nullable Place to) {
        if (from == null || to == null) {
            return Optional.empty();
        }
        String shared = path(commonParent(from.node(), to.node()));
        return Optional.of(shared + "," + from.path().substring(shared.length()) + "," + to.path().substring(shared.length()));
    }

    /** The offset of the place {@code steps} lead to; empty when they lead nowhere. */
    public Optional<Integer> offset(List<Step> steps) {
        Element root = text.document().firstElementChild();
        if (root == null || steps.isEmpty()) {
            return Optional.empty();
        }
        Element parent = root;
        for (Step step : steps.subList(0, steps.size() - 1)) {
            parent = step.element() ? element(parent, step) : null;
            if (parent == null) {
                return Optional.empty();
            }
        }
        Step last = steps.getLast();
        return last.element() ? elementOffset(parent, last) : characterOffset(parent, last);
    }

    /** Whether {@code steps} lead to an element, which can be a whole file, that has text or more than one picture in it. */
    boolean isElementWithSeveralPlaces(List<Step> steps) {
        Element element = elementAt(steps);
        return element != null && (text.visibleBefore(text.offsetAfter(element)) > text.visibleBefore(text.offsetFrom(element))
                || element.getAllElements().stream().filter(each -> PICTURES.contains(each.normalName())).count() > 1);
    }

    /**
     * The steps to a picture, as the reader has them for a page with nothing else.
     *
     * @param number which of the file's pictures it is, from 0
     * @param total  how many there should be
     */
    Optional<String> picture(int number, int total) {
        List<Element> pictures = pictures();
        return pictures.size() == total ? Optional.of(path(pictures.get(number))) : Optional.empty();
    }

    private List<Element> pictures() {
        return text.document().getAllElements().stream().filter(each -> PICTURES.contains(each.normalName())).toList();
    }

    boolean isPicture(List<Step> steps) {
        Element element = elementAt(steps);
        return element != null && PICTURES.contains(element.normalName());
    }

    /**
     * Whether the picture that a place starts with is on a page, whose end is an element or the offset after its last character.
     *
     * @return empty when it doesn't start with one
     */
    Optional<Boolean> hasPictureOf(List<Step> place, List<Step> from, List<Step> to) {
        return thingsFrom(place, 1).stream().filter(thing -> thing.picture() != null).findFirst().map(thing -> {
            Element there = pictures().get(thing.picture().number());
            Node first = nodeAt(from, 0);
            Node last = nodeAt(to, -1);
            return first != null && last != null && text.order(first) <= text.order(there) && text.order(there) <= text.order(lastIn(last));
        });
    }

    /** Whether a place comes after the element that a page ends with, as a picture. Their offsets are the same when nothing else is in between. */
    boolean isAfterElement(List<Step> place, List<Step> end) {
        Node there = nodeAt(place, 0);
        Element element = elementAt(end);
        return there != null && element != null && text.order(there) > text.order(lastIn(element));
    }

    private static Node lastIn(Node node) {
        Node last = node;
        while (last.childNodeSize() > 0) {
            last = last.childNode(last.childNodeSize() - 1);
        }
        return last;
    }

    /** The element that steps lead to, or the text with the character that is so many after the one they lead to. */
    private @Nullable Node nodeAt(List<Step> steps, int further) {
        Element element = elementAt(steps);
        return element != null ? element : offset(steps).map(offset -> offset + further).flatMap(offset -> text.segments().stream()
                .filter(segment -> offset >= segment.start() && offset < segment.end()).findFirst()).map(Segment::node).orElse(null);
    }

    private @Nullable Element elementAt(List<Step> steps) {
        Element element = text.document().firstElementChild();
        for (Step step : steps) {
            element = element != null && step.element() ? element(element, step) : null;
        }
        return element;
    }

    /**
     * A picture. Those without a text in between, not even a blank one, are at the same offset: that of the text after them.
     *
     * @param index  which of the pictures at the offset it is
     * @param number which of the file's pictures it is, from 0
     * @param total  how many there are in the file
     */
    record Picture(int index, int number, int total) {
    }

    /**
     * What a page can start with: a picture, or the visible characters of a text.
     *
     * @param offset of the text's first one, or of the text after the picture
     * @param last   of the text's last one
     */
    record Thing(int offset, int last, @Nullable Picture picture) {
    }

    /** The first pictures and texts from where {@code steps} lead to on, at most so many. */
    List<Thing> thingsFrom(List<Step> steps, int most) {
        // The standard's place before the first child, as for a whole file, is that of the element itself.
        Element element = elementAt(!steps.isEmpty() && steps.getLast().index() == 0 && steps.getLast().element() ? steps.subList(0, steps.size() - 1) : steps);
        int offset = offset(steps).orElse(Integer.MAX_VALUE);
        Node first = element != null ? element : text.segments().stream().filter(segment -> offset >= segment.start() && offset < segment.end())
                .<Node>map(Segment::node).findFirst().orElse(null);
        List<Element> pictures = pictures();
        Map<Integer, List<Element>> byOffset = pictures.stream().collect(Collectors.groupingBy(text::offsetFrom));
        List<Thing> things = new ArrayList<>();
        for (Node node = first; node != null && things.size() < most; node = next(node)) {
            if (node instanceof Element picture && PICTURES.contains(picture.normalName())) {
                int after = text.offsetFrom(picture);
                things.add(new Thing(after, after, new Picture(byOffset.get(after).indexOf(picture), pictures.indexOf(picture), pictures.size())));
            } else if (node instanceof TextNode chunk && segment(chunk) instanceof Segment segment) {
                int[] visible = IntStream.range(node == first && element == null ? offset : segment.start(), segment.end())
                        .filter(i -> HighlightText.isVisible(chunk.getWholeText().charAt(i - segment.start()))).toArray();
                if (visible.length > 0) {
                    things.add(new Thing(visible[0], visible[visible.length - 1], null));
                }
            }
        }
        return things;
    }

    /** In the order of the document. */
    private static @Nullable Node next(Node node) {
        if (node.childNodeSize() > 0) {
            return node.childNode(0);
        }
        Node last = node;
        while (last != null && last.nextSibling() == null) {
            last = last.parent();
        }
        return last == null ? null : last.nextSibling();
    }

    // ---- Offset to steps ----

    private record Place(TextNode node, int offset) {

        String path() {
            int before = offset;
            for (Node sibling = node.previousSibling(); sibling != null && !(sibling instanceof Element); sibling = sibling.previousSibling()) {
                before += sibling instanceof TextNode earlier ? earlier.getWholeText().length() : 0;
            }
            return ChapterCfi.path((Element) node.parent()) + "/" + (2 * elementsBefore(node) + 1) + ":" + before;
        }
    }

    private static String path(Element element) {
        StringBuilder path = new StringBuilder();
        for (Element step = element; !(step.parent() instanceof Document); step = step.parent()) {
            String id = step.id().isEmpty() ? "" : "[" + EpubCfi.escape(step.id()) + "]";
            path.insert(0, "/" + 2 * (elementsBefore(step) + 1) + id);
        }
        return path.toString();
    }

    private static int elementsBefore(Node node) {
        int count = 0;
        for (Node sibling = node.previousSibling(); sibling != null; sibling = sibling.previousSibling()) {
            count += sibling instanceof Element ? 1 : 0;
        }
        return count;
    }

    private static Element commonParent(TextNode a, TextNode b) {
        List<Element> ofA = new ArrayList<>(((Element) a.parent()).parents());
        ofA.addFirst((Element) a.parent());
        Element common = (Element) b.parent();
        while (!ofA.contains(common)) { // Element.equals is identity
            common = common.parent();
        }
        return common;
    }

    private @Nullable Place shownFrom(int offset) {
        int from = offset;
        for (Segment segment : text.segments()) {
            if (from < segment.end() && from >= 0) {
                int local = Math.max(0, from - segment.start());
                int shown = firstNonBlank(segment.node().getWholeText(), local);
                if (shown >= 0) {
                    return new Place(segment.node(), from == offset ? local : shown);
                }
                from = segment.end();
            }
        }
        return offset < 0 ? null : lastShown().orElseGet(() -> place(offset));
    }

    /** After the last character a reader shows; empty when it shows none. */
    private Optional<Place> lastShown() {
        for (Segment segment : text.segments().reversed()) {
            String written = segment.node().getWholeText();
            for (int end = written.length(); end > 0; end--) {
                if (!isJavaScriptSpace(written.charAt(end - 1))) {
                    return Optional.of(new Place(segment.node(), end));
                }
            }
        }
        return Optional.empty();
    }

    private static int firstNonBlank(String text, int from) {
        for (int i = from; i < text.length(); i++) {
            if (!isJavaScriptSpace(text.charAt(i))) {
                return i;
            }
        }
        return -1;
    }

    /** JavaScript's {@code \s}: a no-break space is one. */
    private static boolean isJavaScriptSpace(char c) {
        return c >= '\t' && c <= '\r' || c == '\u00A0' || c == '\uFEFF' || c == '\u2028' || c == '\u2029'
                || Character.getType(c) == Character.SPACE_SEPARATOR;
    }

    /** The character at an offset, between two texts the later one's first; the text's end from there on. */
    private @Nullable Place place(int offset) {
        List<Segment> segments = text.segments();
        if (offset < 0 || segments.isEmpty()) {
            return null;
        }
        Segment last = segments.getLast();
        return segments.stream().filter(segment -> offset < segment.end()).findFirst()
                .map(segment -> new Place(segment.node(), offset - segment.start()))
                .orElseGet(() -> new Place(last.node(), last.length()));
    }

    // ---- Steps to offset ----

    /**
     * The element a step names. When the element at its number has another id than the step, the file changed since: the
     * id says which element was meant.
     */
    private @Nullable Element element(Element parent, Step step) {
        Element there = step.index() >= 2 && step.index() / 2 <= parent.childrenSize() ? parent.child(step.index() / 2 - 1) : null;
        if (step.id() == null || there != null && there.id().equals(step.id())) {
            return there;
        }
        Element meant = text.document().getElementById(step.id());
        return meant == null ? there : meant;
    }

    private Optional<Integer> elementOffset(Element parent, Step step) {
        Element element = element(parent, step);
        if (element != null) {
            return Optional.of(text.offsetFrom(element));
        }
        // The CFI standard's places before the first child and after the last one.
        if (step.index() == 0) {
            return Optional.of(text.offsetFrom(parent));
        }
        return step.index() == 2 * (parent.childrenSize() + 1) ? Optional.of(text.offsetAfter(parent)) : Optional.empty();
    }

    private Optional<Integer> characterOffset(Element parent, Step step) {
        int elementsBefore = step.index() / 2;
        if (elementsBefore > parent.childrenSize()) {
            return Optional.empty();
        }
        Node node = elementsBefore == 0 ? parent.firstChild() : parent.child(elementsBefore - 1).nextSibling();
        int left = step.offset() == null ? 0 : step.offset();
        boolean blank = true;
        for (; node != null && !(node instanceof Element); node = node.nextSibling()) {
            if (node instanceof TextNode chunk) {
                int length = chunk.getWholeText().length();
                Segment segment = segment(chunk);
                if (segment != null && left <= length) {
                    return Optional.of(segment.start() + left);
                }
                left = Math.max(0, left - length);
                blank &= firstNonBlank(chunk.getWholeText(), 0) < 0;
            }
        }
        if (left > 0 && !blank) {
            return Optional.empty();
        }
        return Optional.of(node == null ? text.offsetAfter(parent) : text.offsetFrom(node));
    }

    private @Nullable Segment segment(TextNode node) {
        return text.segments().stream().filter(segment -> segment.node() == node).findFirst().orElse(null);
    }
}
