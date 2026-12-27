package ua.obs.payroll.application.documents;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import ua.obs.payroll.domain.documents.PayrollDocument;

public interface PayrollDocumentRepository {
    void create(PayrollDocument document, byte[] content);
    void update(PayrollDocument document);
    Optional<PayrollDocument> find(UUID clientId, UUID projectId, UUID documentId);
    List<PayrollDocument> list(UUID clientId, UUID projectId, int limit, int page);
    byte[] content(UUID documentId);
}
