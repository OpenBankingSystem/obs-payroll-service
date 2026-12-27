package ua.obs.payroll.web.documents;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import ua.obs.payroll.application.access.PayrollAccess;
import ua.obs.payroll.application.access.PayrollIdentity;
import ua.obs.payroll.application.documents.PayrollDocumentService;
import ua.obs.payroll.domain.PayrollProblem;
import ua.obs.payroll.domain.documents.PayrollDocumentMetadata;
import ua.obs.payroll.web.security.CurrentUser;

@RestController
@RequestMapping("/api/v1/payroll/projects/{projectId}/documents")
public class PublicDocumentController {
    private final PayrollDocumentService documents;
    private final PayrollAccess access;
    public PublicDocumentController(PayrollDocumentService documents, PayrollAccess access) {
        this.documents = documents; this.access = access;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_DOCUMENT_CREATED",operation="CREATE",resourceType="PAYROLL_DOCUMENT")
    public PayrollDocumentMetadata upload(@CurrentUser PayrollIdentity identity, @PathVariable UUID projectId,
            @RequestPart("metadata") DocumentRequests.Upload metadata, @RequestPart("file") MultipartFile file) throws IOException {
        permit(identity, projectId, "MANAGE");
        if (file.getSize() > PayrollDocumentService.MAX_BYTES) throw new PayrollProblem(413, "DOCUMENT_TOO_LARGE");
        return documents.upload(identity.clientId(), projectId, metadata.runId(), metadata.employeeId(), metadata.type(),
                file.getOriginalFilename(), file.getContentType(), file.getBytes(), metadata.bankReference(),
                metadata.documentNumber(), metadata.documentDate(), identity.userId().toString());
    }

    @GetMapping
    public List<PayrollDocumentMetadata> list(@CurrentUser PayrollIdentity identity, @PathVariable UUID projectId,
            @RequestParam(defaultValue = "100") int limit, @RequestParam(defaultValue = "0") int page) {
        permit(identity, projectId, "READ");
        return documents.list(identity.clientId(), projectId, limit, page);
    }

    @GetMapping("/{documentId}")
    public PayrollDocumentMetadata read(@CurrentUser PayrollIdentity identity, @PathVariable UUID projectId,
            @PathVariable UUID documentId) {
        permit(identity, projectId, "READ");
        return documents.read(identity.clientId(), projectId, documentId);
    }

    @GetMapping("/{documentId}/content")
    public ResponseEntity<byte[]> download(@CurrentUser PayrollIdentity identity, @PathVariable UUID projectId,
            @PathVariable UUID documentId) {
        permit(identity, projectId, "READ");
        PayrollDocumentMetadata metadata = documents.read(identity.clientId(), projectId, documentId);
        return DocumentResponses.content(metadata, documents.download(identity.clientId(), projectId, documentId));
    }

    @PatchMapping("/{documentId}")
    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_DOCUMENT_UPDATED",operation="UPDATE",resourceType="PAYROLL_DOCUMENT",resourceIndex=2)
    public PayrollDocumentMetadata revise(@CurrentUser PayrollIdentity identity, @PathVariable UUID projectId,
            @PathVariable UUID documentId, @RequestBody DocumentRequests.Revision revision) {
        permit(identity, projectId, "MANAGE");
        if (revision.expectedVersion() == null) throw new PayrollProblem(400, "EXPECTED_DOCUMENT_VERSION_REQUIRED");
        return documents.revise(identity.clientId(), projectId, documentId, revision.expectedVersion(), revision.state(),
                revision.bankReference(), revision.documentNumber(), revision.documentDate(), identity.userId().toString());
    }

    @DeleteMapping("/{documentId}")
    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_DOCUMENT_REVOKED",operation="CANCEL",resourceType="PAYROLL_DOCUMENT",resourceIndex=2)
    public PayrollDocumentMetadata revoke(@CurrentUser PayrollIdentity identity, @PathVariable UUID projectId,
            @PathVariable UUID documentId, @RequestParam long expectedVersion) {
        permit(identity, projectId, "MANAGE");
        return documents.revoke(identity.clientId(), projectId, documentId, expectedVersion, identity.userId().toString());
    }

    private void permit(PayrollIdentity identity, UUID projectId, String action) {
        access.require(identity, action, "PAYROLL_PROJECT", projectId.toString());
    }
}
