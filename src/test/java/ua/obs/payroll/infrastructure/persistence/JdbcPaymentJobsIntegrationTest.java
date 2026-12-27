package ua.obs.payroll.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import ua.obs.payroll.application.payment.*;

@Testcontainers
@org.springframework.test.context.TestPropertySource(properties="obs.audit.relay-enabled=false")
@SpringBootTest(classes=JdbcPaymentJobsIntegrationTest.Persistence.class,webEnvironment=SpringBootTest.WebEnvironment.NONE,
        properties={"spring.config.name=payroll-job-test","spring.main.banner-mode=off"})
class JdbcPaymentJobsIntegrationTest {
    @Container static final PostgreSQLContainer DATABASE=new PostgreSQLContainer("postgres:18-alpine");
    @Autowired JdbcPaymentJobs jobs;
    @Autowired JdbcTemplate jdbc;
    UUID client;UUID project;UUID run;
    @DynamicPropertySource static void properties(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url",DATABASE::getJdbcUrl);
        properties.add("spring.datasource.username",DATABASE::getUsername);
        properties.add("spring.datasource.password",DATABASE::getPassword);
        properties.add("spring.jpa.hibernate.ddl-auto",()->"validate");
        properties.add("spring.jpa.open-in-view",()->"false");
    }
    @BeforeEach void setup() {
        jdbc.execute("truncate payroll_payment_job,payroll_settlement,payroll_record cascade");
        client=UUID.randomUUID();project=UUID.randomUUID();run=UUID.randomUUID();
        jdbc.update("insert into payroll_record(id,client_id,project_id,kind,revision,data,created_at,updated_at) values (?,?,?,'RUN',1,'{}',current_timestamp,current_timestamp)",run,client,project);
    }
    @Test void replicasClaimDifferentJobsAndCreationReceiptSurvivesPolling() {
        jobs.enqueue(instruction());jobs.enqueue(instruction());
        CompletableFuture<PaymentJob> first=CompletableFuture.supplyAsync(()->jobs.claim(Instant.now()).orElseThrow());
        CompletableFuture<PaymentJob> second=CompletableFuture.supplyAsync(()->jobs.claim(Instant.now()).orElseThrow());
        PaymentJob one=first.join();PaymentJob two=second.join();
        assertThat(one.id()).isNotEqualTo(two.id());assertThat(jobs.claim(Instant.now())).isEmpty();
        UUID external=UUID.randomUUID();
        assertThat(jobs.complete(one,new PaymentDraftReceipt(external,1,"DRAFT"),Instant.now().minusSeconds(1),false)).isTrue();
        PaymentJob poll=jobs.claim(Instant.now()).orElseThrow();
        assertThat(poll.id()).isEqualTo(one.id());assertThat(poll.paymentId()).isEqualTo(external);
        assertThat(poll.instruction()).isEqualTo(one.instruction());
        assertThat(jobs.complete(poll,new PaymentDraftReceipt(external,5,"EXECUTED"),Instant.now(),true)).isTrue();
        assertThat(jobs.claim(Instant.now())).isEmpty();
        assertThat(jobs.list(UUID.randomUUID(),project,run)).isEmpty();
        assertThat(jobs.list(client,project,run).stream().filter(job->job.id().equals(one.id())).findFirst().orElseThrow().state()).isEqualTo("COMPLETE");
    }
    @Test void expiredAndReclaimedLeaseCannotOverwriteNewResults() {
        jobs.enqueue(instruction());PaymentJob first=jobs.claim(Instant.now()).orElseThrow();
        jdbc.update("update payroll_payment_job set lease_until=current_timestamp-interval '1 second' where id=?",first.id());
        UUID external=UUID.randomUUID();
        assertThat(jobs.complete(first,new PaymentDraftReceipt(external,1,"DRAFT"),Instant.now(),false)).isFalse();
        PaymentJob second=jobs.claim(Instant.now()).orElseThrow();
        assertThat(second.leaseId()).isNotEqualTo(first.leaseId());assertThat(second.attempts()).isEqualTo(2);
        assertThat(jobs.complete(second,new PaymentDraftReceipt(external,1,"DRAFT"),Instant.now().plusSeconds(30),false)).isTrue();
        jobs.fail(first,"STALE_FAILURE",Instant.now());
        assertThat(jobs.complete(first,new PaymentDraftReceipt(UUID.randomUUID(),1,"DRAFT"),Instant.now(),false)).isFalse();
        PaymentJob persisted=jobs.list(client,project,run).getFirst();
        assertThat(persisted.paymentId()).isEqualTo(external);assertThat(persisted.lastError()).isNull();
    }
    private PaymentDraftInstruction instruction() {
        UUID id=UUID.randomUUID();
        return new PaymentDraftInstruction(id,client,project,run,id,PayrollPaymentKind.PAYROLL_SALARY,UUID.randomUUID(),
                "Працівник","1234567890","UA213223130000026007233566001","Банк",10000,LocalDate.of(2026,10,10),"Заробітна плата",null);
    }
    @Configuration(proxyBeanMethods=false) @EnableAutoConfiguration
    @EntityScan(basePackageClasses=PayrollRecordEntity.class)
    @Import({JdbcPaymentJobs.class,JacksonPayrollJson.class,ua.obs.payroll.audit.ServiceAudit.class,ua.obs.payroll.audit.AuditTrail.class,ua.obs.payroll.audit.AuditEventFactory.class,ua.obs.payroll.audit.AuditAttemptAspect.class})
    static class Persistence {
        @Bean ua.obs.messaging.AuditOutboxStore auditOutboxStore(javax.sql.DataSource dataSource,
                org.springframework.transaction.PlatformTransactionManager manager) {
            return new ua.obs.messaging.AuditOutboxStore(dataSource, manager, "payroll");
        }
    }
}
