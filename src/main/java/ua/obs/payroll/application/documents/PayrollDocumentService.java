package ua.obs.payroll.application.documents;

import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.payroll.application.port.ProjectScope;
import ua.obs.payroll.application.port.DocumentReferenceScope;
import ua.obs.payroll.domain.PayrollProblem;
import ua.obs.payroll.domain.PayrollRules;
import ua.obs.payroll.domain.documents.DocumentState;
import ua.obs.payroll.domain.documents.DocumentType;
import ua.obs.payroll.domain.documents.PayrollDocument;
import ua.obs.payroll.domain.documents.PayrollDocumentMetadata;

@Service
@Transactional
public class PayrollDocumentService {
    private ua.obs.payroll.audit.ServiceAudit auditEvents;
    @org.springframework.beans.factory.annotation.Autowired
    public void auditEvents(ua.obs.payroll.audit.ServiceAudit auditEvents) { this.auditEvents=auditEvents; }

    public static final int MAX_BYTES = 10 * 1024 * 1024;
    private static final Set<String> MIME_TYPES = Set.of("application/pdf", "application/xml", "text/xml", "text/csv", "text/plain");
    private final PayrollDocumentRepository documents;
    private final ProjectScope projects;
    private final DocumentReferenceScope references;
    private final Clock clock;

    public PayrollDocumentService(PayrollDocumentRepository documents, ProjectScope projects,
            DocumentReferenceScope references, Clock clock) {
        this.documents = documents;
        this.projects = projects;
        this.references = references;
        this.clock = clock;
    }

    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_DOCUMENT_CREATED", operation="CREATE", resourceType="PAYROLL_DOCUMENT", clientIndex=0, callerIndex=7)
    public PayrollDocumentMetadata store(UUID clientId, UUID projectId, UUID runId, DocumentType type,
            String name, String mime, byte[] content, String actor) {
        return upload(clientId, projectId, runId, null, type, name, mime, content, null, null, null, actor);
    }

    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_DOCUMENT_CREATED", operation="CREATE", resourceType="PAYROLL_DOCUMENT", clientIndex=0, callerIndex=11)
    public PayrollDocumentMetadata upload(UUID clientId, UUID projectId, UUID runId, UUID employeeId,
            DocumentType type, String name, String mime, byte[] content, String bankReference,
            String documentNumber, LocalDate documentDate, String actor) {
        projects.requireProject(clientId, projectId);
        references.requireReferences(clientId, projectId, runId, employeeId);
        if (type == null) throw new PayrollProblem(400, "DOCUMENT_TYPE_REQUIRED");
        validateFile(name, mime, content);
        actor = bounded(actor, 255, true);
        bankReference = bounded(bankReference, 128, false);
        documentNumber = bounded(documentNumber, 128, false);
        Instant now = clock.instant();
        PayrollDocumentMetadata metadata = new PayrollDocumentMetadata(PayrollRules.nextId(now), clientId, projectId,
                runId, employeeId, type, name, mime, content.length, hash(content), bankReference, documentNumber,
                documentDate, DocumentState.STORED, 1, actor, now, actor, now);
        documents.create(new PayrollDocument(metadata), content.clone());
        auditEvents.success(auditEvents.caller(actor,clientId),"PAYROLL_DOCUMENT_CREATED","CREATE","PAYROLL_DOCUMENT",metadata.id(),metadata.version());
        return metadata;
    }

    @Transactional(readOnly = true)
    public List<PayrollDocumentMetadata> list(UUID clientId, UUID projectId, int limit, int page) {
        projects.requireProject(clientId, projectId);
        if (limit < 1 || limit > 200 || page < 0 || page > 1_000_000) throw new PayrollProblem(400, "INVALID_DOCUMENT_PAGE");
        return documents.list(clientId, projectId, limit, page).stream().map(PayrollDocument::metadata).toList();
    }

    @Transactional(readOnly = true)
    public PayrollDocumentMetadata read(UUID clientId, UUID projectId, UUID documentId) {
        return require(clientId, projectId, documentId).metadata();
    }

    @Transactional(readOnly = true)
    public byte[] download(UUID clientId, UUID projectId, UUID documentId) {
        PayrollDocumentMetadata metadata = require(clientId, projectId, documentId).metadata();
        if (metadata.state() == DocumentState.REVOKED) throw new PayrollProblem(410, "DOCUMENT_REVOKED");
        return documents.content(metadata.id()).clone();
    }

    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_DOCUMENT_UPDATED", operation="UPDATE", resourceType="PAYROLL_DOCUMENT", clientIndex=0, callerIndex=8)
    public PayrollDocumentMetadata revise(UUID clientId, UUID projectId, UUID documentId, long expectedVersion,
            DocumentState state, String bankReference, String documentNumber, LocalDate documentDate, String actor) {
        PayrollDocument document = require(clientId, projectId, documentId);
        PayrollDocument revised = document.revise(expectedVersion, state, bounded(bankReference, 128, false),
                bounded(documentNumber, 128, false), documentDate, bounded(actor, 255, true), clock.instant());
        documents.update(revised);
        auditEvents.success(auditEvents.caller(actor,clientId),state==DocumentState.REVOKED?"PAYROLL_DOCUMENT_REVOKED":"PAYROLL_DOCUMENT_UPDATED",state==DocumentState.REVOKED?"CANCEL":"UPDATE","PAYROLL_DOCUMENT",documentId,revised.metadata().version());
        return revised.metadata();
    }

    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_DOCUMENT_REVOKED", operation="CANCEL", resourceType="PAYROLL_DOCUMENT", clientIndex=0, callerIndex=4)
    public PayrollDocumentMetadata revoke(UUID clientId, UUID projectId, UUID documentId, long expectedVersion, String actor) {
        PayrollDocumentMetadata metadata = require(clientId, projectId, documentId).metadata();
        return revise(clientId, projectId, documentId, expectedVersion, DocumentState.REVOKED,
                metadata.bankReference(), metadata.documentNumber(), metadata.documentDate(), actor);
    }

    private PayrollDocument require(UUID clientId, UUID projectId, UUID documentId) {
        projects.requireProject(clientId, projectId);
        return documents.find(clientId, projectId, documentId)
                .orElseThrow(() -> new PayrollProblem(404, "DOCUMENT_NOT_FOUND"));
    }

    static void validateFile(String name, String mime, byte[] content) {
        bounded(name, 255, true);
        if (name.contains("/") || name.contains("\\") || name.equals(".") || name.equals("..")) {
            throw new PayrollProblem(400, "INVALID_DOCUMENT_FILENAME");
        }
        if (!MIME_TYPES.contains(mime == null ? "" : mime)) throw new PayrollProblem(415, "UNSUPPORTED_DOCUMENT_TYPE");
        if (content == null || content.length == 0) throw new PayrollProblem(400, "DOCUMENT_CONTENT_REQUIRED");
        if (content.length > MAX_BYTES) throw new PayrollProblem(413, "DOCUMENT_TOO_LARGE");
        if ("application/pdf".equals(mime)) {
            if (content.length < 5 || !new String(content, 0, 5, StandardCharsets.US_ASCII).equals("%PDF-")) {
                throw new PayrollProblem(400, "INVALID_PDF_DOCUMENT");
            }
            return;
        }
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(content)).toString();
        } catch (CharacterCodingException exception) { throw new PayrollProblem(400, "DOCUMENT_UTF8_REQUIRED"); }
        if (text.codePoints().anyMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\r' && c != '\t')) {
            throw new PayrollProblem(400, "INVALID_DOCUMENT_TEXT");
        }
        if (mime.endsWith("xml")) {
            try {
                DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
                factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
                factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
                factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
                factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
                factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
                factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
                factory.setXIncludeAware(false);
                factory.setExpandEntityReferences(false);
                javax.xml.parsers.DocumentBuilder builder = factory.newDocumentBuilder();
                builder.setErrorHandler(new org.xml.sax.helpers.DefaultHandler() {
                    @Override
                    public void error(org.xml.sax.SAXParseException exception) throws org.xml.sax.SAXException { throw exception; }
                    @Override
                    public void fatalError(org.xml.sax.SAXParseException exception) throws org.xml.sax.SAXException { throw exception; }
                });
                builder.parse(new ByteArrayInputStream(content));
            } catch (Exception exception) { throw new PayrollProblem(400, "INVALID_XML_DOCUMENT"); }
        }
    }

    private static String bounded(String value, int maximum, boolean required) {
        if (value == null || value.isBlank()) {
            if (required) throw new PayrollProblem(400, "INVALID_DOCUMENT_METADATA");
            return null;
        }
        if (value.length() > maximum || value.codePoints().anyMatch(Character::isISOControl)) {
            throw new PayrollProblem(400, "INVALID_DOCUMENT_METADATA");
        }
        return value;
    }

    private static String hash(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (java.security.NoSuchAlgorithmException exception) { throw new IllegalStateException(exception); }
    }
}
