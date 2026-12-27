package ua.obs.payroll.web.documents;

import java.time.LocalDate;
import java.util.UUID;
import ua.obs.payroll.domain.documents.DocumentState;
import ua.obs.payroll.domain.documents.DocumentType;

public final class DocumentRequests {
    private DocumentRequests() { }
    public record Upload(DocumentType type, UUID runId, UUID employeeId, String bankReference,
                         String documentNumber, LocalDate documentDate) { }
    public record Revision(Long expectedVersion, DocumentState state, String bankReference,
                           String documentNumber, LocalDate documentDate) { }
}
