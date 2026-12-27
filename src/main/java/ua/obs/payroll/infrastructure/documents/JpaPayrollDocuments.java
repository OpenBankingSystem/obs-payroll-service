package ua.obs.payroll.infrastructure.documents;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;
import ua.obs.payroll.application.documents.PayrollDocumentRepository;
import ua.obs.payroll.domain.PayrollProblem;
import ua.obs.payroll.domain.documents.PayrollDocument;
import ua.obs.payroll.domain.documents.PayrollDocumentMetadata;

@Repository
public class JpaPayrollDocuments implements PayrollDocumentRepository {
    private final DocumentJpaRepository documents;
    private final DocumentContentJpaRepository contents;

    public JpaPayrollDocuments(DocumentJpaRepository documents, DocumentContentJpaRepository contents) {
        this.documents = documents; this.contents = contents;
    }

    @Override
    public void create(PayrollDocument document, byte[] content) {
        documents.saveAndFlush(DocumentEntity.create(document));
        contents.save(new DocumentContentEntity(document.metadata().id(), content));
    }

    @Override
    public void update(PayrollDocument document) {
        PayrollDocumentMetadata metadata = document.metadata();
        DocumentEntity entity = documents.findByIdAndClientIdAndProjectId(metadata.id(), metadata.clientId(), metadata.projectId())
                .orElseThrow(() -> new PayrollProblem(404, "DOCUMENT_NOT_FOUND"));
        if (entity.domain().metadata().version() != metadata.version() - 1) {
            throw new PayrollProblem(409, "DOCUMENT_VERSION_CONFLICT");
        }
        entity.apply(metadata);
        documents.saveAndFlush(entity);
    }

    @Override
    public Optional<PayrollDocument> find(UUID clientId, UUID projectId, UUID documentId) {
        return documents.findByIdAndClientIdAndProjectId(documentId, clientId, projectId).map(DocumentEntity::domain);
    }

    @Override
    public List<PayrollDocument> list(UUID clientId, UUID projectId, int limit, int page) {
        return documents.findByClientIdAndProjectIdOrderByCreatedAtDescIdDesc(clientId, projectId, PageRequest.of(page, limit))
                .stream().map(DocumentEntity::domain).toList();
    }

    @Override
    public byte[] content(UUID documentId) {
        return contents.findById(documentId).map(entity -> entity.content.clone())
                .orElseThrow(() -> new PayrollProblem(503, "DOCUMENT_CONTENT_UNAVAILABLE"));
    }
}
