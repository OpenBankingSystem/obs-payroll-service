package ua.obs.payroll.infrastructure.documents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import ua.obs.payroll.application.documents.PayrollDocumentService;
import ua.obs.payroll.application.port.DocumentReferenceScope;
import ua.obs.payroll.application.port.ProjectScope;
import ua.obs.payroll.domain.documents.DocumentState;
import ua.obs.payroll.domain.documents.DocumentType;
import ua.obs.payroll.domain.documents.PayrollDocumentMetadata;

@Testcontainers
@org.springframework.test.context.TestPropertySource(properties="obs.audit.relay-enabled=false")
@SpringBootTest(classes = PayrollDocumentsPersistenceTest.PersistenceConfiguration.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"spring.config.name=payroll-document-persistence-test", "spring.main.banner-mode=off"})
class PayrollDocumentsPersistenceTest {
    @Container static final PostgreSQLContainer DATABASE = new PostgreSQLContainer("postgres:18-alpine");
    @Autowired PayrollDocumentService service;
    @Autowired JdbcTemplate jdbc;

    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", DATABASE::getJdbcUrl);
        properties.add("spring.datasource.username", DATABASE::getUsername);
        properties.add("spring.datasource.password", DATABASE::getPassword);
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        properties.add("spring.jpa.open-in-view", () -> "false");
        properties.add("spring.flyway.enabled", () -> "true");
    }

    @Test void persistsByteaAndAdvancesEveryRevisionWithImmutableContents() {
        UUID client = UUID.randomUUID(); UUID project = UUID.randomUUID();
        byte[] bytes = "employee,net\nІван,1200.00\n".getBytes(StandardCharsets.UTF_8);
        PayrollDocumentMetadata metadata = service.store(client, project, null, DocumentType.PAYROLL_REGISTER,
                "salary.csv", "text/csv", bytes, "spiffe://obs.test/document-owner");
        assertThat(service.download(client, project, metadata.id())).isEqualTo(bytes);
        assertThat(jdbc.queryForObject("SELECT content FROM payroll_document_content WHERE id=?", byte[].class, metadata.id())).isEqualTo(bytes);
        PayrollDocumentMetadata revised = service.revise(client, project, metadata.id(), 1, DocumentState.STORED,
                null, null, null, "spiffe://obs.test/document-owner");
        assertThat(revised.version()).isEqualTo(2);
        assertThat(service.read(client, project, metadata.id()).version()).isEqualTo(2);
        assertThatThrownBy(() -> service.revoke(client, project, metadata.id(), 1, "spiffe://obs.test/document-owner")).hasMessage("DOCUMENT_VERSION_CONFLICT");
        service.revoke(client, project, metadata.id(), 2, "spiffe://obs.test/document-owner");
        assertThat(service.read(client, project, metadata.id()).version()).isEqualTo(3);
        assertThat(service.read(client, project, metadata.id()).sha256()).isEqualTo(metadata.sha256());
        assertThat(jdbc.queryForObject("SELECT content FROM payroll_document_content WHERE id=?", byte[].class, metadata.id())).isEqualTo(bytes);
        assertThatThrownBy(() -> service.download(client, project, metadata.id())).hasMessage("DOCUMENT_REVOKED");
    }

    @Test void persistedMetadataQueriesAreBoundToTenantAndProject() {
        UUID client = UUID.randomUUID(); UUID project = UUID.randomUUID();
        PayrollDocumentMetadata metadata = service.store(client, project, null, DocumentType.AGREEMENT,
                "agreement.txt", "text/plain", "Договір".getBytes(StandardCharsets.UTF_8), "spiffe://obs.test/document-user");
        assertThat(service.list(client, project, 100, 0)).containsExactly(metadata);
        assertThat(service.list(UUID.randomUUID(), project, 100, 0)).isEmpty();
        assertThatThrownBy(() -> service.read(client, UUID.randomUUID(), metadata.id())).hasMessage("DOCUMENT_NOT_FOUND");
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan(basePackageClasses = DocumentEntity.class)
    @EnableJpaRepositories(basePackageClasses = DocumentJpaRepository.class)
    @Import({JpaPayrollDocuments.class, PayrollDocumentService.class,ua.obs.payroll.audit.ServiceAudit.class,ua.obs.payroll.audit.AuditTrail.class,ua.obs.payroll.audit.AuditEventFactory.class,ua.obs.payroll.audit.AuditAttemptAspect.class})
    static class PersistenceConfiguration {
        @Bean ua.obs.messaging.AuditOutboxStore auditOutboxStore(javax.sql.DataSource dataSource,
                org.springframework.transaction.PlatformTransactionManager manager) {
            return new ua.obs.messaging.AuditOutboxStore(dataSource, manager, "payroll");
        }
        @Bean Clock clock() { return Clock.fixed(Instant.parse("2026-10-10T12:00:00Z"), ZoneOffset.UTC); }
        @Bean ProjectScope projects() { return (client, project) -> { }; }
        @Bean DocumentReferenceScope references() { return (client, project, run, employee) -> { }; }
    }
}
