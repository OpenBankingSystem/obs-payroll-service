package ua.obs.payroll.infrastructure.documents;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface DocumentContentJpaRepository extends JpaRepository<DocumentContentEntity, UUID> { }
