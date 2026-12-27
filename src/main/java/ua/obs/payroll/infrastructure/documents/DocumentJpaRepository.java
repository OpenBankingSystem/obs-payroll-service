package ua.obs.payroll.infrastructure.documents;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

interface DocumentJpaRepository extends JpaRepository<DocumentEntity, UUID> {
    Optional<DocumentEntity> findByIdAndClientIdAndProjectId(UUID id, UUID clientId, UUID projectId);
    List<DocumentEntity> findByClientIdAndProjectIdOrderByCreatedAtDescIdDesc(UUID clientId, UUID projectId, Pageable pageable);
}
