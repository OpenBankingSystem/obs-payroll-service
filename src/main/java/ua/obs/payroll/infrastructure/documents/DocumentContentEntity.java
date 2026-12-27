package ua.obs.payroll.infrastructure.documents;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;

@Entity
@Table(name = "payroll_document_content")
class DocumentContentEntity {
    @Id UUID id;
    @Column(nullable = false, columnDefinition = "bytea") byte[] content;
    protected DocumentContentEntity() { }
    DocumentContentEntity(UUID id, byte[] content) { this.id = id; this.content = content.clone(); }
}
