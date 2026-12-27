package ua.obs.payroll.web.documents;

import java.nio.charset.StandardCharsets;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import ua.obs.payroll.domain.documents.PayrollDocumentMetadata;

final class DocumentResponses {
    private DocumentResponses() { }
    static ResponseEntity<byte[]> content(PayrollDocumentMetadata metadata, byte[] content) {
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(metadata.mimeType()))
                .contentLength(content.length).header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(metadata.fileName(), StandardCharsets.UTF_8).build().toString())
                .body(content);
    }
}
