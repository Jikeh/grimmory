package org.booklore.service.moonsync.position.mobi;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** libmobi's limits on what it writes, in {@code char[151]}: what {@code mobitool} 0.12 makes of books with ids of these lengths. */
class LibmobiMarkupTest {

    private static final String FILE = "part00001.html#";

    private static LibmobiMarkup.Kf8Targets to(String address) {
        return new LibmobiMarkup.Kf8Targets() {
            @Override
            public String place(int fragment, int offset) {
                return address;
            }

            @Override
            public String flow(int number) {
                return null;
            }

            @Override
            public String resource(int number) {
                return null;
            }
        };
    }

    private static String linkWithId(int length) {
        String html = "<a href=\"kindle:pos:fid:0001:off:0000000001\">x</a>";
        return LibmobiMarkup.withKf8Links(EditedBytes.of(html.getBytes(StandardCharsets.US_ASCII)), false,
                to(FILE + "i".repeat(length))).bytes();
    }

    @Test
    void aLinkOneTooLongLosesItsClosingQuoteAndALongerOneIsLeftAsItWas() {
        assertThat(linkWithId(133)).isEqualTo("<a href=\"" + FILE + "i".repeat(133) + "\">x</a>");
        assertThat(linkWithId(134)).isEqualTo("<a href=\"" + FILE + "i".repeat(134) + ">x</a>");
        assertThat(linkWithId(135)).isEqualTo("<a href=\"kindle:pos:fid:0001:off:0000000001\">x</a>");
    }

    @Test
    void aTargetInTheContentsOneTooLongLosesItsLastCharacterAndALongerOneItsId() {
        assertThat(LibmobiContents.target(FILE + "i".repeat(135))).isEqualTo(FILE + "i".repeat(135));
        assertThat(LibmobiContents.target(FILE + "i".repeat(136))).isEqualTo(FILE + "i".repeat(135));
        assertThat(LibmobiContents.target(FILE + "i".repeat(137))).isEqualTo("part00001.html");
    }
}
