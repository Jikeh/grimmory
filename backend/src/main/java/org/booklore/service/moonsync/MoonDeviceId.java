package org.booklore.service.moonsync;

import lombok.RequiredArgsConstructor;
import org.booklore.model.entity.AppSettingEntity;
import org.booklore.repository.AppSettingsRepository;
import org.booklore.service.moonsync.position.format.MoonFormatException;
import org.booklore.service.moonsync.position.format.MoonPosition;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonStore;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.Optional;

/**
 * Which device a position sent to Moon+ says it is from. Moon+ ignores one with its own ID when it opens a book, and asks
 * whether to jump to one with another.
 */
@Component
@RequiredArgsConstructor
class MoonDeviceId {

    /** Not one of the settings: nobody chooses it, and saving those mustn't change it. */
    static final String NAME = "moon_sync_device_id";

    private final AppSettingsRepository repository;

    /** Grimmory's own: a number like Moon+'s, which is the time it was made ({@code A.deviceRandomID}), and then kept. */
    synchronized String own() {
        return existing().orElseGet(() -> {
            AppSettingEntity setting = new AppSettingEntity();
            setting.setName(NAME);
            setting.setVal(Long.toString(System.currentTimeMillis()));
            return repository.save(setting).getVal();
        });
    }

    /** Whether a position says that it is from Grimmory. One that was sent with a borrowed ID doesn't. */
    boolean isOwn(String device) {
        return existing().filter(device::equals).isPresent();
    }

    private Optional<String> existing() {
        return Optional.ofNullable(repository.findByName(NAME)).map(AppSettingEntity::getVal);
    }

    /**
     * The one Moon+ last wrote, as readsync does: in the book's own position or else in the newest one of any book.
     *
     * @param last the book's last position; null when Moon+ has none
     * @return empty when Moon+ wrote no position yet
     */
    Optional<String> borrowed(MoonStore store, @Nullable MoonPosition last) {
        String own = existing().orElse(null);
        if (last != null && !last.deviceId().equals(own)) {
            return Optional.of(last.deviceId());
        }
        return store.list().stream()
                .filter(file -> MoonFile.isPosition(file.name()))
                .sorted(Comparator.comparing(MoonFile::modifiedAt).reversed())
                .flatMap(file -> store.read(file.name()).stream())
                .flatMap(content -> deviceIn(content).stream())
                .filter(device -> !device.equals(own))
                .findFirst();
    }

    private static Optional<String> deviceIn(byte[] position) {
        try {
            return Optional.of(MoonPosition.parse(new String(position, StandardCharsets.UTF_8)).deviceId());
        } catch (MoonFormatException _) {
            return Optional.empty();
        }
    }
}
