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

/** With Moon+ itself: {@code just api test-moon-phone-checks}. Nobody can use the phone meanwhile; these take about 15 minutes. */
@EnabledIfEnvironmentVariable(named = RealPhone.DRIVER, matches = ".+")
class PhoneMoonFidelityTest extends MoonFidelityChecks {

    private static final String ULYSSES = "TEST - ULYSSES.epub";

    private RealPhone real;
    private MoonReader phone;

    @BeforeEach
    void connect() throws IOException {
        real = RealPhone.connect();
        MoonCfiConverter ulysses = new MoonCfiConverter(EpubPackage.read(real.fileOf(ULYSSES)), MoonRenderMode.DEFAULT);
        phone = real.reader(chapter -> ulysses.chapterTitle(chapter).orElseThrow());
    }

    @Override
    MoonStore folder() {
        return real.folder();
    }

    @Override
    MoonReader phone() {
        return phone;
    }

    @Override
    MoonBook epub() {
        return RealPhone.onPhone(ULYSSES);
    }

    @Override
    MoonBook pdf() {
        return RealPhone.onPhone("TEST - CS FOR DUMMIES.pdf");
    }

    @Override
    int tolerance() {
        return MoonScenariosDatabaseTest.ONE_LINE;
    }
}
