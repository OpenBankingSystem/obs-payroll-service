package ua.obs.payroll.application.port;
import java.util.UUID;
public interface DocumentReferenceScope { void requireReferences(UUID clientId, UUID projectId, UUID runId, UUID employeeId); }
