package org.booklore.service.moonsync.position.mobi;

/**
 * What decoding a book may still take. Many places in a book can point to the same few bytes, so one made for it could ask
 * for thousands of times its size, or for hours of work.
 */
final class MobiBudget {

    /** The largest book at hand, all of Shakespeare, has 6 MB of text. */
    static final int TEXT = 32 << 20;

    private final String what;
    private long left;

    MobiBudget(String what, long limit) {
        this.what = what;
        this.left = limit;
    }

    void spend(long amount) {
        left -= amount;
        if (left < 0) {
            throw new MobiContentException("the book has too much " + what);
        }
    }
}
