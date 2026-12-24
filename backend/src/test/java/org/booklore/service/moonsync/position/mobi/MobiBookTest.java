package org.booklore.service.moonsync.position.mobi;

import org.booklore.service.moonsync.position.mobi.MobiBook.Format;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link MobiBook} against what Grimmory's reader makes of the same books. The expected texts are foliate's, as the
 * harness ({@code mobi-sections}) shows them; it compares every section of a corpus, this names the rules.
 */
class MobiBookTest {

    @TempDir
    private Path folder;

    private static List<MobiSection> sections(String book) {
        return MobiBook.read(TestMobis.path(book)).sections();
    }

    private MobiBook read(byte[] book) {
        return MobiBook.read(TestMobis.write(folder, book));
    }

    // ---- Which half ----

    @Test
    void aJointFileIsReadAsKf8() {
        MobiBook book = MobiBook.read(TestMobis.path(TestMobis.JOINT));
        assertThat(book.format()).isEqualTo(Format.KF8);
        assertThat(book.sections()).extracting(MobiSection::size).containsExactly(66531, 29041);
        assertThat(book.sections()).allMatch(MobiSection::xml).allMatch(book::isExact);
    }

    @Test
    void aJointFileWithAnUnreadableSecondHeaderIsReadAsMobi6() {
        byte[] book = TestMobis.bytes(TestMobis.JOINT);
        ByteBuffer.wrap(book).putInt(TestMobis.start(book, 66) + 16, 0); // "MOBI"
        assertThat(read(book).format()).isEqualTo(Format.MOBI6);
    }

    @Test
    void aJointFileWithADamagedSecondHeaderIsRefused() {
        byte[] book = TestMobis.bytes(TestMobis.JOINT);
        ByteBuffer buffer = ByteBuffer.wrap(book);
        int header = TestMobis.start(book, 66);
        int exth = header + 16 + buffer.getInt(header + 20);
        buffer.putInt(exth + 16, 0); // the length of the first entry
        assertThatThrownBy(() -> read(book)).isInstanceOf(MobiContentException.class).hasMessageContaining("EXTH");
    }

    @Test
    void aFileThatCantBeReadIsNotADamagedBook() throws IOException {
        MobiRecords records;
        try (RandomAccessFile file = new RandomAccessFile(TestMobis.path(TestMobis.JOINT).toFile(), "r")) {
            records = MobiRecords.of(file);
        }
        // Else a failing disk would pass for a file without a KF8 half.
        assertThatThrownBy(() -> MobiSource.kf8Half(records, 66)).isInstanceOf(UncheckedIOException.class);
    }

    // ---- MOBI6 ----

    @Test
    void aMobi6TextIsCutAtItsPageBreaks() {
        MobiBook book = MobiBook.read(TestMobis.path(TestMobis.EDGE_CASES_MOBI6));
        assertThat(book.format()).isEqualTo(Format.MOBI6);
        assertThat(book.sections()).hasSize(7).noneMatch(MobiSection::xml);
        assertThat(book.sections().get(2).html()).startsWith("<a id=\"filepos").contains("<h2>One</h2>").doesNotContainIgnoringCase("pagebreak");
        assertThat(book.sections().get(3).html()).as("between two page breaks").isEmpty();
        assertThat(book.sections().get(3).size()).as("the page break itself counts").isEqualTo("<mbp:pagebreak />".length());
        assertThat(book.sections().get(2).cfi()).isEqualTo("/6/6");
    }

    @Test
    void linkTargetsBecomeAnchors() {
        String html = sections(TestMobis.EDGE_CASES_MOBI6).get(2).html();
        // One for each way the same place is written, in the order of the links.
        assertThat(html).containsPattern("In the <a id=\"filepos0000000(\\d{3})\"></a><a id=\"filepos\\1\"></a>middle of a sentence");
        assertThat(html).as("in the middle of a tag").containsPattern("<p <a id=\"filepos\\d{10}\"></a>align=");
    }

    @Test
    void sectionsTheReaderReadsBeforeTheLinksGetNoAnchors() {
        assertThat(sections(TestMobis.EDGE_CASES_MOBI6).subList(0, 2)).extracting(MobiSection::html)
                .noneMatch(html -> html.contains("<a id="))
                .satisfiesExactly(first -> assertThat(first).contains("<h1>Edge cases"),
                        contents -> assertThat(contents).contains("<p>Nor does this one."));
    }

    @Test
    void aTableStaysInItsParagraphWithoutADocumentType() {
        assertThat(sections(TestMobis.EDGE_CASES_MOBI6).get(2).text().document().select("p > table")).hasSize(1);
    }

    @Test
    void htmlIsParsedTwice() {
        // The first line break after <pre> is dropped each time, and <xmp> keeps what the first result was escaped with.
        assertThat(sections(TestMobis.EDGE_CASES_MOBI6).get(2).text().document().selectFirst("pre").wholeText()).startsWith("A line break");
        assertThat(sections(TestMobis.EDGE_CASES_MOBI6).get(6).text().document().selectFirst("xmp").wholeText())
                .isEqualTo("&lt;b&gt;raw &amp; text&lt;/b&gt;");
    }

    @Test
    void htmlThatSaysItIsInAnotherEncodingIsNotExact() {
        MobiBook book = MobiBook.read(TestMobis.path(TestMobis.EDGE_CASES_MOBI6));
        assertThat(book.sections()).filteredOn(section -> !book.isExact(section)).extracting(MobiSection::index).containsExactly(4, 5);
        assertThat(book.sections().get(4).tree(true).head().select("meta")).hasSize(1);
        assertThat(book.sections().get(5).tree(true).body().select("meta")).as("behind the anchor").hasSize(1);
    }

    // ---- KF8 ----

    @Test
    void fragmentsGoIntoTheirSkeletonOneAfterTheOther() {
        MobiSection section = sections(TestMobis.EDGE_CASES_KF8).get(1);
        assertThat(section.html()).contains("<body aid=\"0\"><div><p id=\"a\">The first – with “more” bytes than characters.</p>"
                + "<section><p>The second is inside <a href=").contains("</p><p>The third.</p></section></div><p>After them.</p></body>");
        assertThat(section.size()).isEqualTo(section.html().getBytes(StandardCharsets.UTF_8).length);
    }

    @Test
    void aFileWithoutFragmentsIsSkippedButCounted() {
        assertThat(sections(TestMobis.EDGE_CASES_KF8)).extracting(MobiSection::shown).containsExactly(true, true, true, true, false, true, true);
        assertThat(sections(TestMobis.EDGE_CASES_KF8).get(5).cfi()).isEqualTo("/6/12");
    }

    @Test
    void aDrawingWithAPictureReplacesTheLastImageThatShowsIt() {
        assertThat(sections(TestMobis.EDGE_CASES_KF8).getFirst().text().document().select("p").getFirst().wholeText())
                .isEqualTo("A drawing with a picture, twice:  and CoverDrawn text.");
        assertThat(sections(TestMobis.EDGE_CASES_KF8).getFirst().text().document().select("img")).hasSize(2);
    }

    @Test
    void aFileThatIsNotWellFormedMakesOthersUncertain() {
        MobiBook book = MobiBook.read(TestMobis.path(TestMobis.EDGE_CASES_KF8));
        assertThat(book.sections()).extracting(MobiSection::xml).containsExactly(true, true, true, true, true, false, true);
        // The first two are the same as HTML. In the last one, HTML doesn't close the anchor.
        assertThat(book.sections().subList(0, 2)).allMatch(book::isExact);
        assertThat(book.isExact(book.sections().get(5))).isTrue();
        assertThat(book.isExact(book.sections().get(6))).isFalse();
        assertThat(book.sections().get(6).tree(false).select("#closed")).hasSize(1);
        assertThat(book.sections().get(6).tree(true).select("#closed").size()).isGreaterThan(1);
    }

    @Test
    void whatTheBrowserReadsInAnotherWayIsNotExact() {
        MobiBook book = MobiBook.read(TestMobis.path(TestMobis.EDGE_CASES_KF8));
        assertThat(book.sections().get(2).html()).startsWith("<?xml version=\"1.0\" encoding=\"windows-1252\"?>");
        assertThat(book.isExact(book.sections().get(2))).isFalse();
        assertThat(book.sections().get(3).drawings()).as("damaged").hasSize(1);
        assertThat(book.isExact(book.sections().get(3))).isFalse();
    }

    // ---- Books that can't be read ----

    @Test
    void aProtectedBookIsRefused() {
        byte[] book = TestMobis.bytes(TestMobis.EDGE_CASES_KF8);
        ByteBuffer.wrap(book).putShort(TestMobis.start(book, 0) + 12, (short) 2);
        assertThatThrownBy(() -> read(book)).isInstanceOf(MobiContentException.class).hasMessageContaining("protected");
    }

    @Test
    void aBookWithAProtectedKf8HalfIsRefusedToo() {
        byte[] book = TestMobis.bytes(TestMobis.JOINT);
        ByteBuffer.wrap(book).putShort(TestMobis.start(book, 66) + 12, (short) 2);
        assertThatThrownBy(() -> read(book)).isInstanceOf(MobiContentException.class).hasMessageContaining("protected");
    }

    @Test
    void anotherFileIsRefused() {
        assertThatThrownBy(() -> MobiBook.read(TestMobis.path("ulysses.epub"))).isInstanceOf(MobiContentException.class);
        assertThatThrownBy(() -> read(new byte[0])).isInstanceOf(MobiContentException.class);
        assertThatThrownBy(() -> MobiBook.read(folder.resolve("missing.mobi"))).isInstanceOf(MobiContentException.class);
    }

    @Test
    void aDamagedBookNeverFailsInAnotherWay() {
        Random random = new Random(7);
        for (String name : List.of(TestMobis.EDGE_CASES_MOBI6, TestMobis.EDGE_CASES_KF8)) {
            byte[] whole = TestMobis.bytes(name);
            int read = 0;
            for (int i = 0; i < 400; i++) {
                byte[] damaged = whole.clone();
                for (int j = random.nextInt(1, 6); j > 0; j--) {
                    damaged[random.nextInt(damaged.length)] = (byte) random.nextInt();
                }
                try {
                    MobiBook book = read(damaged);
                    book.sections().stream().filter(MobiSection::shown).forEach(book::isExact);
                    read++;
                } catch (MobiContentException _) {
                    // refused, as it may be
                }
            }
            assertThat(read).as("of 400 books made of %s", name).isBetween(20, 399);
        }
    }
}
