package ua.obs.payroll.domain;

import java.time.Instant;
import java.util.UUID;

public record RecordSnapshot(UUID id, UUID clientId, UUID projectId, UUID employeeId, String kind, String period,
        String externalReference, String taxId, long revision, String data, Instant createdAt, Instant updatedAt) { }
