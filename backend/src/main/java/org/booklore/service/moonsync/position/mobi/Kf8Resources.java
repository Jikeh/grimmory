package org.booklore.service.moonsync.position.mobi;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Whether Grimmory's reader can open a file of a KF8 book. It first loads everything the file refers to, and what that
 * refers to in turn. When one of these isn't in the book, it doesn't show the file at all ({@code mobi.js},
 * {@code replaceResources}).
 */
final class Kf8Resources {

    private static final Pattern REFERENCE = Pattern.compile("kindle:(flow|embed):(\\w+)(?:\\?mime=(\\w+/[-+.\\w]+))?");
    /** What the reader looks for references in. */
    private static final Set<String> TEXTS = Set.of("application/xhtml+xml", "text/html", "text/css", "image/svg+xml");
    /** The reader has no limit. A resource that refers to itself keeps it waiting for ever. */
    private static final int MAX_DEPTH = 50;
    private static final long NOT_A_NUMBER = -1;
    private static final long NONE = 0xFFFFFFFFL;

    private record Resource(boolean flow, long number, boolean isText) {
    }

    private final MobiSource source;
    private final Kf8Text text;
    private final Map<Resource, Boolean> loaded = new HashMap<>();

    Kf8Resources(MobiSource source, Kf8Text text) {
        this.source = source;
        this.text = text;
    }

    boolean hasAllOf(String html) {
        return hasAllOf(html, 0);
    }

    private boolean hasAllOf(String referring, int depth) {
        Matcher reference = REFERENCE.matcher(referring);
        while (reference.find()) {
            Resource resource = new Resource(reference.group(1).equals("flow"), number(reference.group(2)),
                    reference.group(3) != null && TEXTS.contains(reference.group(3)));
            Boolean known = loaded.get(resource);
            boolean loads = known != null ? known : depth < MAX_DEPTH && loads(resource, depth + 1);
            loaded.put(resource, loads);
            if (!loads) {
                return false;
            }
        }
        return true;
    }

    private boolean loads(Resource resource, int depth) {
        if (resource.flow() && (resource.number() == NOT_A_NUMBER || resource.number() >= NONE)) {
            return true; // the reader takes it for one without content
        }
        Long first = source.first().others().resources();
        long record = first == null || resource.number() == NOT_A_NUMBER ? -1 : first + resource.number() - 1;
        if (resource.flow() ? resource.number() >= text.flows().size() : !source.file().has(record)) {
            return false;
        }
        return !resource.isText()
                || hasAllOf(new String(resource.flow() ? text.flow((int) resource.number()) : source.file().record(record),
                StandardCharsets.ISO_8859_1), depth);
    }

    /** JavaScript's {@code parseInt} to the base 32: the digits it starts with. */
    private static long number(String written) {
        long number = NOT_A_NUMBER;
        for (int i = 0; i < written.length() && Character.digit(written.charAt(i), 32) >= 0; i++) {
            number = Math.min(NONE, Math.max(0, number) * 32 + Character.digit(written.charAt(i), 32));
        }
        return number;
    }
}
