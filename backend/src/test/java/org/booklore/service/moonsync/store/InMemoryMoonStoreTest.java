package org.booklore.service.moonsync.store;

class InMemoryMoonStoreTest extends MoonStoreContract {

    @Override
    protected MoonStore newStore() {
        return new InMemoryMoonStore(clock);
    }
}
