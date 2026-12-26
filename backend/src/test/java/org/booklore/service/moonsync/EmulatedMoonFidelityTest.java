package org.booklore.service.moonsync;

import org.booklore.service.moonsync.emulator.EmulatedMoonReader;
import org.booklore.service.moonsync.emulator.MoonBook;
import org.booklore.service.moonsync.emulator.MoonReader;
import org.booklore.service.moonsync.emulator.MoonSettings;
import org.booklore.service.moonsync.store.InMemoryMoonStore;
import org.booklore.service.moonsync.store.MoonStore;

import java.time.Clock;

class EmulatedMoonFidelityTest extends MoonFidelityChecks {

    private final MoonStore folder = new InMemoryMoonStore(Clock.systemUTC());
    private final MoonReader phone = new EmulatedMoonReader(folder, Clock.systemUTC(), "1738611943423", MoonSettings.likeThePhone());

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
        return RealPhone.onPhone("Ulysses.epub");
    }

    @Override
    MoonBook pdf() {
        return RealPhone.onPhone("Dummies.pdf");
    }

    @Override
    int tolerance() {
        return 0;
    }
}
