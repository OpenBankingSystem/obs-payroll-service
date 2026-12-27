package ua.obs.payroll.domain.documents;

import java.time.Instant;
import java.time.LocalDate;
import ua.obs.payroll.domain.PayrollProblem;

/** Document contents remain immutable; bank processing changes only the metadata revision. */
public final class PayrollDocument {
    private final PayrollDocumentMetadata data;

    public PayrollDocument(PayrollDocumentMetadata data) { this.data = java.util.Objects.requireNonNull(data); }
    public PayrollDocumentMetadata metadata() { return data; }

    public PayrollDocument revise(long expectedVersion, DocumentState state, String bankReference,
            String documentNumber, LocalDate documentDate, String actor, Instant now) {
        if (expectedVersion != data.version()) throw new PayrollProblem(409, "DOCUMENT_VERSION_CONFLICT");
        if (data.state() == DocumentState.REVOKED) throw new PayrollProblem(409, "DOCUMENT_REVOKED");
        if (state == null || !transition(data.state(), state)) throw new PayrollProblem(409, "INVALID_DOCUMENT_TRANSITION");
        return new PayrollDocument(new PayrollDocumentMetadata(data.id(), data.clientId(), data.projectId(),
                data.runId(), data.employeeId(), data.type(), data.fileName(), data.mimeType(), data.size(), data.sha256(),
                bankReference, documentNumber, documentDate, state, data.version() + 1,
                data.createdBy(), data.createdAt(), actor, now));
    }

    private static boolean transition(DocumentState from, DocumentState to) {
        if (from == to || to == DocumentState.REVOKED) return true;
        return switch (from) {
            case STORED -> to == DocumentState.SUBMITTED;
            case SUBMITTED -> to == DocumentState.ACCEPTED || to == DocumentState.REJECTED;
            case REJECTED -> to == DocumentState.SUBMITTED;
            case ACCEPTED, REVOKED -> false;
        };
    }
}
