package ua.obs.payroll.web.documents;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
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
import ua.obs.payroll.application.documents.PayrollDocumentService;
import ua.obs.payroll.domain.PayrollProblem;
import ua.obs.payroll.domain.documents.PayrollDocumentMetadata;
import ua.obs.payroll.web.security.WorkloadIdentity;

@RestController
@RequestMapping({"/crm/v1/clients/{clientId}/payroll/projects/{projectId}/documents",
        "/internal/v1/clients/{clientId}/payroll/projects/{projectId}/documents"})
public class MachineDocumentController {
    private final PayrollDocumentService documents;
    public MachineDocumentController(PayrollDocumentService documents) { this.documents = documents; }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_DOCUMENT_CREATED",operation="CREATE",resourceType="PAYROLL_DOCUMENT")
    public PayrollDocumentMetadata upload(@AuthenticationPrincipal WorkloadIdentity identity, @PathVariable UUID clientId,
            @PathVariable UUID projectId, @RequestPart("metadata") DocumentRequests.Upload metadata,
            @RequestPart("file") MultipartFile file) throws IOException {
        if (file.getSize() > PayrollDocumentService.MAX_BYTES) throw new PayrollProblem(413, "DOCUMENT_TOO_LARGE");
        return documents.upload(clientId, projectId, metadata.runId(), metadata.employeeId(), metadata.type(),
                file.getOriginalFilename(), file.getContentType(), file.getBytes(), metadata.bankReference(),
                metadata.documentNumber(), metadata.documentDate(), identity.workload());
    }

    @GetMapping
    public List<PayrollDocumentMetadata> list(@PathVariable UUID clientId, @PathVariable UUID projectId,
            @RequestParam(defaultValue = "100") int limit, @RequestParam(defaultValue = "0") int page) {
        return documents.list(clientId, projectId, limit, page);
    }

    @GetMapping("/{documentId}")
    public PayrollDocumentMetadata read(@PathVariable UUID clientId, @PathVariable UUID projectId, @PathVariable UUID documentId) {
        return documents.read(clientId, projectId, documentId);
    }

    @GetMapping("/{documentId}/content")
    public ResponseEntity<byte[]> download(@PathVariable UUID clientId, @PathVariable UUID projectId,
            @PathVariable UUID documentId) {
        PayrollDocumentMetadata metadata = documents.read(clientId, projectId, documentId);
        return DocumentResponses.content(metadata, documents.download(clientId, projectId, documentId));
    }

    @PatchMapping("/{documentId}")
    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_DOCUMENT_UPDATED",operation="UPDATE",resourceType="PAYROLL_DOCUMENT",resourceIndex=3)
    public PayrollDocumentMetadata revise(@AuthenticationPrincipal WorkloadIdentity identity, @PathVariable UUID clientId,
            @PathVariable UUID projectId, @PathVariable UUID documentId, @RequestBody DocumentRequests.Revision revision) {
        if (revision.expectedVersion() == null) throw new PayrollProblem(400, "EXPECTED_DOCUMENT_VERSION_REQUIRED");
        return documents.revise(clientId, projectId, documentId, revision.expectedVersion(), revision.state(),
                revision.bankReference(), revision.documentNumber(), revision.documentDate(), identity.workload());
    }

    @DeleteMapping("/{documentId}")
    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_DOCUMENT_REVOKED",operation="CANCEL",resourceType="PAYROLL_DOCUMENT",resourceIndex=3)
    public PayrollDocumentMetadata revoke(@AuthenticationPrincipal WorkloadIdentity identity, @PathVariable UUID clientId,
            @PathVariable UUID projectId, @PathVariable UUID documentId, @RequestParam long expectedVersion) {
        return documents.revoke(clientId, projectId, documentId, expectedVersion, identity.workload());
    }
}
