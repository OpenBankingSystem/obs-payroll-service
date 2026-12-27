package ua.obs.payroll.domain.documents;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record PayrollDocumentMetadata(UUID id, UUID clientId, UUID projectId, UUID runId, UUID employeeId,
        DocumentType type, String fileName, String mimeType, long size, String sha256, String bankReference,
        String documentNumber, LocalDate documentDate, DocumentState state, long version,
        String createdBy, Instant createdAt, String updatedBy, Instant updatedAt) { }
