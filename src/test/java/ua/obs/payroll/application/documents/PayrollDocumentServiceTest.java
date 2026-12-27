package ua.obs.payroll.application.documents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ua.obs.payroll.application.port.DocumentReferenceScope;
import ua.obs.payroll.application.port.ProjectScope;
import ua.obs.payroll.domain.PayrollProblem;
import ua.obs.payroll.domain.documents.DocumentState;
import ua.obs.payroll.domain.documents.DocumentType;
import ua.obs.payroll.domain.documents.PayrollDocument;
import ua.obs.payroll.domain.documents.PayrollDocumentMetadata;

class PayrollDocumentServiceTest {
    private final UUID client = UUID.randomUUID();
    private final UUID project = UUID.randomUUID();
    private final ProjectScope projects = mock(ProjectScope.class);
    private final DocumentReferenceScope references = mock(DocumentReferenceScope.class);
    private final MemoryDocuments documents = new MemoryDocuments();
    private final Clock clock = Clock.fixed(Instant.parse("2026-10-10T12:00:00Z"), ZoneOffset.UTC);
    private PayrollDocumentService service;

    @BeforeEach void setup() { service = new PayrollDocumentService(documents, projects, references, clock); service.auditEvents(org.mockito.Mockito.mock(ua.obs.payroll.audit.ServiceAudit.class)); }

    @Test void uploadedBytesAreImmutableAndMetadataDoesNotIncludeContents() {
        UUID run = UUID.randomUUID();
        byte[] content = "employee,net\nІван,100\n".getBytes(StandardCharsets.UTF_8);
        PayrollDocumentMetadata metadata = service.store(client, project, run, DocumentType.PAYROLL_REGISTER,
                "salary.csv", "text/csv", content, "crm");
        content[0] = 0;
        byte[] downloaded = service.download(client, project, metadata.id());
        assertThat(downloaded[0]).isEqualTo((byte) 'e');
        downloaded[0] = 0;
        assertThat(service.download(client, project, metadata.id())[0]).isEqualTo((byte) 'e');
        assertThat(metadata.sha256()).matches("[a-f0-9]{64}");
        assertThat(metadata.version()).isEqualTo(1);
        assertThat(metadata.createdAt()).isEqualTo(clock.instant());
        verify(references).requireReferences(client, project, run, null);
        assertThat(service.list(client, project, 100, 0)).containsExactly(metadata);
    }

    @Test void documentIdsCannotCrossClientOrProjectBoundaries() {
        PayrollDocumentMetadata metadata = upload();
        problem(() -> service.read(UUID.randomUUID(), project, metadata.id()), 404, "DOCUMENT_NOT_FOUND");
        problem(() -> service.download(client, UUID.randomUUID(), metadata.id()), 404, "DOCUMENT_NOT_FOUND");
        doThrow(new PayrollProblem(404, "PROJECT_NOT_FOUND")).when(projects).requireProject(any(), any());
        problem(() -> service.read(client, project, metadata.id()), 404, "PROJECT_NOT_FOUND");
    }

    @Test void staleMetadataRevisionsAndRevokedDownloadsAreRejected() {
        PayrollDocumentMetadata metadata = upload();
        PayrollDocumentMetadata submitted = service.revise(client, project, metadata.id(), 1, DocumentState.SUBMITTED,
                "bank-1", "agreement-1", null, "crm");
        assertThat(submitted.version()).isEqualTo(2);
        problem(() -> service.revoke(client, project, metadata.id(), 1, "crm"), 409, "DOCUMENT_VERSION_CONFLICT");
        PayrollDocumentMetadata accepted = service.revise(client, project, metadata.id(), 2, DocumentState.ACCEPTED,
                "bank-1", "agreement-1", null, "bank");
        assertThat(accepted.version()).isEqualTo(3);
        problem(() -> service.revise(client, project, metadata.id(), 3, DocumentState.STORED,
                null, null, null, "crm"), 409, "INVALID_DOCUMENT_TRANSITION");
        service.revoke(client, project, metadata.id(), 3, "crm");
        problem(() -> service.download(client, project, metadata.id()), 410, "DOCUMENT_REVOKED");
        assertThat(service.read(client, project, metadata.id()).sha256()).isEqualTo(metadata.sha256());
    }

    @Test void oversizedMislabelledAndMalformedDocumentsAreRejected() {
        problem(() -> store("salary.csv", "text/csv", new byte[PayrollDocumentService.MAX_BYTES + 1]), 413, "DOCUMENT_TOO_LARGE");
        problem(() -> store("salary.pdf", "application/pdf", "fake".getBytes(StandardCharsets.UTF_8)), 400, "INVALID_PDF_DOCUMENT");
        problem(() -> store("../salary.csv", "text/csv", "a,b".getBytes(StandardCharsets.UTF_8)), 400, "INVALID_DOCUMENT_FILENAME");
        problem(() -> store("salary.txt", "text/plain", new byte[] {(byte) 0xff}), 400, "DOCUMENT_UTF8_REQUIRED");
        problem(() -> store("salary.html", "text/html", "<html/>".getBytes(StandardCharsets.UTF_8)), 415, "UNSUPPORTED_DOCUMENT_TYPE");
        problem(() -> service.list(client, project, 201, 0), 400, "INVALID_DOCUMENT_PAGE");
    }

    @Test void xmlCannotResolveFileOrNetworkEntities() {
        String entity = "<!DOCTYPE x [<!ENTITY private SYSTEM 'file:///etc/passwd'>]><x>&private;</x>";
        problem(() -> store("registry.xml", "application/xml", entity.getBytes(StandardCharsets.UTF_8)), 400, "INVALID_XML_DOCUMENT");
        PayrollDocumentMetadata xml = store("registry.xml", "application/xml", "<registry/>".getBytes(StandardCharsets.UTF_8));
        assertThat(xml.mimeType()).isEqualTo("application/xml");
    }

    private PayrollDocumentMetadata upload() { return store("salary.csv", "text/csv", "a,b\n".getBytes(StandardCharsets.UTF_8)); }
    private PayrollDocumentMetadata store(String name, String mime, byte[] content) {
        return service.store(client, project, null, DocumentType.AGREEMENT, name, mime, content, "user");
    }
    private static void problem(Runnable action, int status, String code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(PayrollProblem.class, problem -> {
            assertThat(problem.httpStatus()).isEqualTo(status); assertThat(problem.code()).isEqualTo(code);
        });
    }

    static class MemoryDocuments implements PayrollDocumentRepository {
        final Map<UUID, PayrollDocument> documents = new HashMap<>();
        final Map<UUID, byte[]> content = new HashMap<>();
        public void create(PayrollDocument document, byte[] bytes) { documents.put(document.metadata().id(), document); content.put(document.metadata().id(), bytes.clone()); }
        public void update(PayrollDocument document) { documents.put(document.metadata().id(), document); }
        public Optional<PayrollDocument> find(UUID client, UUID project, UUID id) {
            return Optional.ofNullable(documents.get(id)).filter(document -> document.metadata().clientId().equals(client)
                    && document.metadata().projectId().equals(project));
        }
        public List<PayrollDocument> list(UUID client, UUID project, int limit, int page) {
            return documents.values().stream().filter(document -> document.metadata().clientId().equals(client)
                    && document.metadata().projectId().equals(project)).skip((long) page * limit).limit(limit).toList();
        }
        public byte[] content(UUID id) { return content.get(id).clone(); }
    }
}
