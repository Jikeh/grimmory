package org.booklore.service.moonsync;

import org.booklore.service.moonsync.emulator.MoonBook;
import org.booklore.service.moonsync.emulator.MoonReader;
import org.booklore.service.moonsync.position.epub.EpubPackage;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter;
import org.booklore.service.moonsync.position.epub.MoonRenderMode;
import org.booklore.service.moonsync.store.MoonStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.nio.file.Files;

/**
 * With Moon+ itself: {@code just api test-moon-phone-checks}. In Pride and Prejudice, where the driver knows the places of two sentences, and whose
 * highlight file may be written ({@link RealPhone#withHighlightsOf}).
 */
@EnabledIfEnvironmentVariable(named = RealPhone.DRIVER, matches = ".+")
class PhoneMoonNoteFidelityTest extends MoonNoteFidelityChecks {

    private static final String PRIDE = "TEST - Pride Prejudice.epub";

    private MoonStore folder;
    private MoonReader phone;
    private MoonBook book;

    @BeforeEach
    void connect() throws IOException {
        RealPhone real = RealPhone.connect();
        MoonCfiConverter pride = new MoonCfiConverter(EpubPackage.read(real.fileOf(PRIDE)), MoonRenderMode.DEFAULT);
        folder = real.withHighlightsOf(PRIDE);
        phone = real.reader(chapter -> pride.chapterTitle(chapter).orElseThrow());
        book = RealPhone.onPhone(PRIDE, Files.size(real.fileOf(PRIDE)));
    }

    @Override
    MoonStore folder() {
        return folder;
    }

    @Override
    MoonReader phone() {
        return phone;
    }

    @Override
    MoonBook epub() {
        return book;
    }
}
