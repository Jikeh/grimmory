package org.booklore.repository;

import org.booklore.model.entity.MoonDownloadEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface MoonDownloadRepository extends JpaRepository<MoonDownloadEntity, Long> {

    List<MoonDownloadEntity> findByUserId(Long userId);

    Optional<MoonDownloadEntity> findByUserIdAndBookFileId(Long userId, Long bookFileId);
}
