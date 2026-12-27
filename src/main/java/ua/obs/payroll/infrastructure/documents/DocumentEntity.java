package ua.obs.payroll.infrastructure.documents;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import ua.obs.payroll.domain.documents.DocumentState;
import ua.obs.payroll.domain.documents.DocumentType;
import ua.obs.payroll.domain.documents.PayrollDocument;
import ua.obs.payroll.domain.documents.PayrollDocumentMetadata;

@Entity
@Table(name = "payroll_documents")
class DocumentEntity {
    @Id UUID id;
    @Column(nullable = false) UUID clientId;
    @Column(nullable = false) UUID projectId;
    UUID runId;
    UUID employeeId;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 32) DocumentType type;
    @Column(nullable = false, length = 255) String fileName;
    @Column(nullable = false, length = 64) String mimeType;
    @Column(nullable = false) long size;
    @Column(nullable = false, length = 64) String sha256;
    @Column(length = 128) String bankReference;
    @Column(length = 128) String documentNumber;
    LocalDate documentDate;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 32) DocumentState state;
    @Version Long version;
    @Column(nullable = false) long revision;
    @Column(nullable = false, length = 255) String createdBy;
    @Column(nullable = false) Instant createdAt;
    @Column(nullable = false, length = 255) String updatedBy;
    @Column(nullable = false) Instant updatedAt;

    protected DocumentEntity() { }

    static DocumentEntity create(PayrollDocument document) {
        PayrollDocumentMetadata data = document.metadata();
        DocumentEntity entity = new DocumentEntity();
        entity.id = data.id(); entity.clientId = data.clientId(); entity.projectId = data.projectId();
        entity.runId = data.runId(); entity.employeeId = data.employeeId(); entity.type = data.type();
        entity.fileName = data.fileName(); entity.mimeType = data.mimeType(); entity.size = data.size();
        entity.sha256 = data.sha256(); entity.createdBy = data.createdBy(); entity.createdAt = data.createdAt();
        entity.apply(data);
        return entity;
    }

    void apply(PayrollDocumentMetadata data) {
        revision = data.version();
        bankReference = data.bankReference(); documentNumber = data.documentNumber(); documentDate = data.documentDate();
        state = data.state(); updatedBy = data.updatedBy(); updatedAt = data.updatedAt();
    }

    PayrollDocument domain() {
        return new PayrollDocument(new PayrollDocumentMetadata(id, clientId, projectId, runId, employeeId,
                type, fileName, mimeType, size, sha256, bankReference, documentNumber, documentDate,
                state, revision, createdBy, createdAt, updatedBy, updatedAt));
    }
}
