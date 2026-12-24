package org.booklore.repository;

import org.booklore.model.entity.MoonSyncStateEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface MoonSyncStateRepository extends JpaRepository<MoonSyncStateEntity, Long> {
}
