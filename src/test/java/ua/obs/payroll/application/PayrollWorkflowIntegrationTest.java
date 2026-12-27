package ua.obs.payroll.application;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import ua.obs.payroll.PayrollApplication;
import ua.obs.payroll.application.documents.PayrollDocumentService;
import ua.obs.payroll.application.payment.PaymentJob;
import ua.obs.payroll.application.payment.PayrollPaymentKind;
import ua.obs.payroll.application.port.PayrollJson;
import ua.obs.payroll.domain.AlreadyPaidTaxes;
import ua.obs.payroll.domain.EmployeeDetails;
import ua.obs.payroll.domain.MonthlyReport;
import ua.obs.payroll.domain.Payee;
import ua.obs.payroll.domain.PayrollProblem;
import ua.obs.payroll.domain.PayrollRun;
import ua.obs.payroll.domain.ProjectDetails;
import ua.obs.payroll.domain.RecordSnapshot;
import ua.obs.payroll.domain.TimeEntry;
import ua.obs.payroll.domain.compensation.Compensation;
import ua.obs.payroll.domain.compensation.CompensationType;
import ua.obs.payroll.domain.compensation.WorkSummary;
import ua.obs.payroll.domain.documents.DocumentState;
import ua.obs.payroll.domain.documents.DocumentType;
import ua.obs.payroll.domain.documents.PayrollDocumentMetadata;
import ua.obs.payroll.domain.tax.EmployeeTaxProfile;
import ua.obs.payroll.domain.tax.ContributionCategory;
import ua.obs.payroll.infrastructure.access.GrpcBankingAccess;
import ua.obs.payroll.infrastructure.payment.GrpcPaymentGateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;

@org.springframework.test.context.TestPropertySource(properties="obs.audit.relay-enabled=false")
@SpringBootTest(classes = {PayrollApplication.class, PayrollWorkflowIntegrationTest.FixedClock.class}, properties = {
        "spring.config.name=isolated",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.jpa.open-in-view=false",
        "spring.jpa.properties.hibernate.default_schema=payroll",
        "spring.datasource.hikari.connection-init-sql=SET search_path TO payroll",
        "spring.flyway.enabled=true",
        "spring.flyway.schemas=payroll",
        "spring.flyway.default-schema=payroll",
        "payroll.worker.enabled=false"
})
@Testcontainers
class PayrollWorkflowIntegrationTest {
    private static final YearMonth OCTOBER = YearMonth.of(2026, 10);
    private static final String IBAN = "UA243003350000026205263545874";
    private static final String ACTOR = "spiffe://obs.test/crm";
    @Container static final PostgreSQLContainer DATABASE = new PostgreSQLContainer("postgres:18-alpine");

    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", DATABASE::getJdbcUrl);
        properties.add("spring.datasource.username", DATABASE::getUsername);
        properties.add("spring.datasource.password", DATABASE::getPassword);
    }

    @Autowired PayrollRegistry registry;
    @Autowired PayrollJson json;
    @Autowired PayrollDocumentService documents;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean GrpcBankingAccess access;
    @MockitoBean GrpcPaymentGateway gateway;
    private UUID client;
    private UUID project;

    @BeforeEach void setup() {
        jdbc.execute("truncate payroll.audit_outbox,payroll_document_content,payroll_documents,payroll_payment_job,payroll_settlement,payroll_audit,payroll_receipt,payroll_record cascade");
        client = UUID.randomUUID();
        project = registry.createProject(client, projectDetails("contract-1"), ACTOR, "project-1").id();
    }

    @Test void payrollAuditIsAtomicAndIdempotentWithoutEmployeeContent() {
        var details=employeeDetails("audit-employee","1234567890",CompensationType.FIXED,4_000_000);
        var created=registry.createEmployee(client,project,details,ACTOR,"audit-employee");
        long before=jdbc.queryForObject("SELECT count(*) FROM payroll.audit_outbox",Long.class);
        registry.createEmployee(client,project,details,ACTOR,"audit-employee");
        registry.read(client,project,"EMPLOYEE",created.id());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payroll.audit_outbox",Long.class)).isEqualTo(before);
        assertThat(jdbc.queryForList("SELECT payload FROM payroll.audit_outbox",String.class)).allSatisfy(payload -> assertThat(payload).doesNotContain("1234567890","audit-employee",IBAN));
        assertThatThrownBy(() -> registry.updateEmployee(client,project,created.id(),0,details,ACTOR,"audit-stale"))
                .hasMessage("REVISION_CONFLICT");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payroll.audit_outbox WHERE payload::jsonb->>'reasonCode'='REVISION_CONFLICT'",Long.class)).isEqualTo(1);
        assertThat(registry.read(client,project,"EMPLOYEE",created.id()).revision()).isEqualTo(created.revision());
    }

    @Test void monthlySettlementPersistsTaxesAndSubtractsPaidAdvanceAndPaidTaxesOnce() {
        RecordSnapshot employee = employee("employee-1", "1234567890", CompensationType.FIXED, 3_000_000);
        PayrollDocumentMetadata proof = evidence(employee.id());
        WorkSummary work = new WorkSummary(9_600, 9_600, 500_000, 0, 1_000_000, 3_500_000L, 2_695_000L);
        MonthlyReport report = monthly("MONTHLY", fixed(3_000_000), work,
                new AlreadyPaidTaxes(180_000, 50_000, 220_000), List.of(proof.id()), "report-1");
        registry.report(client, project, employee.id(), OCTOBER, 0, report, ACTOR, "report-1");
        RecordSnapshot calculated = calculate(employee.id(), "calculate-1");
        PayrollRun snapshot = run(calculated);
        assertThat(snapshot.taxPolicy().version()).isEqualTo("UA-PAYROLL-2026-1");
        assertThat(snapshot.taxPolicy().maximumContributionBaseMinor()).isEqualTo(17_294_000);
        assertThat(snapshot.totals().grossMinor()).isEqualTo(3_500_000);
        assertThat(snapshot.totals().incomeTaxMinor()).isEqualTo(630_000);
        assertThat(snapshot.totals().militaryLevyMinor()).isEqualTo(175_000);
        assertThat(snapshot.totals().contributionMinor()).isEqualTo(770_000);
        assertThat(snapshot.totals().netMinor()).isEqualTo(2_695_000);
        assertThat(snapshot.totals().payableNetMinor()).isEqualTo(1_695_000);
        assertThat(snapshot.totals().incomeTaxPayableMinor()).isEqualTo(450_000);
        assertThat(snapshot.totals().militaryLevyPayableMinor()).isEqualTo(125_000);
        assertThat(snapshot.totals().contributionPayableMinor()).isEqualTo(550_000);
        assertThat(snapshot.lines().getFirst().calculation().advancesPaidMinor()).isEqualTo(1_000_000);

        RecordSnapshot finalized = finalizeRun(calculated, "finalize-1");
        PayrollRun completed = run(finalized);
        assertThat(finalized.revision()).isEqualTo(2);
        assertThat(completed.state()).isEqualTo("FINALIZED");
        List<PaymentJob> jobs = registry.payments(client, project, finalized.id());
        assertThat(jobs).hasSize(4).allSatisfy(job -> {
            assertThat(job.state()).isEqualTo("PENDING");
            assertThat(job.paymentId()).isNull();
            assertThat(job.clientId()).isEqualTo(client);
            assertThat(job.instruction().runId()).isEqualTo(finalized.id());
        });
        Map<PayrollPaymentKind, Long> amounts = jobs.stream().collect(Collectors.toMap(job -> job.instruction().kind(), job -> job.instruction().amountMinor()));
        assertThat(amounts).containsExactlyInAnyOrderEntriesOf(Map.of(
                PayrollPaymentKind.PAYROLL_SALARY, 1_695_000L,
                PayrollPaymentKind.PAYROLL_PIT, 450_000L,
                PayrollPaymentKind.PAYROLL_MILITARY, 125_000L,
                PayrollPaymentKind.PAYROLL_ESV, 550_000L));
        assertThat(jobs.stream().filter(job -> job.instruction().kind() == PayrollPaymentKind.PAYROLL_ESV).findFirst().orElseThrow().instruction().budgetCode()).isNull();
        String csv = new String(documents.download(client, project, completed.registerDocumentId()), StandardCharsets.UTF_8);
        assertThat(csv).contains("16950.00", "2026-10", "Іван Петренко");
        verifyNoInteractions(gateway);
    }

    @Test void dailyTimeIsRequiredAndBothMonthlyAndDailyReportsMustAgreeWithStoredTime() {
        RecordSnapshot employee = employee("hourly", "1234567890", CompensationType.HOURLY, 20_000);
        Compensation compensation = new Compensation(CompensationType.HOURLY, 20_000);
        WorkSummary exact = new WorkSummary(450, 480, 0, 0, 0, null, null);
        MonthlyReport daily = monthly("DAILY", compensation, exact, null, List.of(), "daily-report");
        problem("DAILY_TIME_REQUIRED", () -> registry.report(client, project, employee.id(), OCTOBER, 0, daily, ACTOR, "report-before-time"));
        registry.time(client, project, employee.id(), OCTOBER.atDay(1), 0,
                new TimeEntry(OCTOBER.atDay(1), 450, 480, "day-1", null), ACTOR, "day-1");
        WorkSummary mismatch = new WorkSummary(480, 480, 0, 0, 0, null, null);
        problem("TIME_REPORT_MISMATCH", () -> registry.report(client, project, employee.id(), OCTOBER, 0,
                monthly("DAILY", compensation, mismatch, null, List.of(), "bad-daily"), ACTOR, "bad-daily"));
        problem("TIME_REPORT_MISMATCH", () -> registry.report(client, project, employee.id(), OCTOBER, 0,
                monthly("MONTHLY", compensation, mismatch, null, List.of(), "bad-monthly"), ACTOR, "bad-monthly"));
        registry.report(client, project, employee.id(), OCTOBER, 0, daily, ACTOR, "exact-report");
        assertThat(run(calculate(employee.id(), "calculate-hourly")).totals().grossMinor()).isEqualTo(150_000);
    }

    @Test void laterTimeChangeInvalidatesCalculatedRunWithoutCreatingDocumentsOrPayments() {
        RecordSnapshot employee = employee("hourly", "1234567890", CompensationType.HOURLY, 20_000);
        registry.time(client, project, employee.id(), OCTOBER.atDay(1), 0,
                new TimeEntry(OCTOBER.atDay(1), 450, 480, "day-1", null), ACTOR, "day-1");
        registry.report(client, project, employee.id(), OCTOBER, 0,
                monthly("DAILY", new Compensation(CompensationType.HOURLY, 20_000),
                        new WorkSummary(450, 480, 0, 0, 0, null, null), null, List.of(), "daily-report"), ACTOR, "report-1");
        RecordSnapshot calculated = calculate(employee.id(), "calculate-1");
        registry.time(client, project, employee.id(), OCTOBER.atDay(1), 1,
                new TimeEntry(OCTOBER.atDay(1), 480, 480, "day-1", null), ACTOR, "changed-day");
        problem("TIME_REPORT_MISMATCH", () -> finalizeRun(calculated, "finalize-stale-time"));
        assertThat(run(registry.read(client, project, "RUN", calculated.id())).state()).isEqualTo("CALCULATED");
        assertThat(count("payroll_settlement")).isZero();
        assertThat(count("payroll_payment_job")).isZero();
        assertThat(count("payroll_documents")).isZero();
    }

    @Test void calculatedSnapshotRemainsImmutableAndStaleEmployeeRevisionCannotFinalize() {
        RecordSnapshot employee = employee("employee", "1234567890", CompensationType.FIXED, 3_000_000);
        report(employee.id());
        RecordSnapshot calculated = calculate(employee.id(), "calculate-1");
        EmployeeDetails changed = employeeDetails("employee", "1234567890", CompensationType.FIXED, 4_000_000);
        registry.updateEmployee(client, project, employee.id(), 1, changed, ACTOR, "employee-update");
        PayrollRun stored = run(registry.read(client, project, "RUN", calculated.id()));
        assertThat(stored.lines().getFirst().employee().compensation().rateMinor()).isEqualTo(3_000_000);
        assertThat(stored.totals().grossMinor()).isEqualTo(3_000_000);
        assertThat(registry.read(client, project, "RUN", calculated.id()).data()).isEqualTo(calculated.data());
        problem("REVISION_CONFLICT", () -> finalizeRun(calculated, "finalize-stale"));
        assertThat(count("payroll_settlement")).isZero();
        assertThat(count("payroll_payment_job")).isZero();
    }

    @Test void changedProjectAndReportRevisionsCannotFinalizeEarlierCalculations() {
        RecordSnapshot employee = employee("employee", "1234567890", CompensationType.FIXED, 3_000_000);
        report(employee.id());
        RecordSnapshot calculated = calculate(employee.id(), "calculate-1");
        registry.updateProject(client, project, 1, projectDetails("contract-2"), ACTOR, "project-update");
        problem("REVISION_CONFLICT", () -> finalizeRun(calculated, "finalize-old-project"));
        RecordSnapshot newCalculation = calculate(employee.id(), "calculate-2");
        registry.report(client, project, employee.id(), OCTOBER, 1,
                monthly("MONTHLY", fixed(3_000_000), new WorkSummary(9_600, 9_600, 100_000, 0, 0, null, null), null, List.of(), "report-2"), ACTOR, "report-update");
        problem("REVISION_CONFLICT", () -> finalizeRun(newCalculation, "finalize-old-report"));
        assertThat(count("payroll_payment_job")).isZero();
    }

    @Test void concurrentFinalizationWithTheSameKeyCreatesOneSettlementRegisterAndOutboxSet() throws Exception {
        RecordSnapshot employee = employee("employee", "1234567890", CompensationType.FIXED, 3_000_000);
        report(employee.id());
        RecordSnapshot calculated = calculate(employee.id(), "calculate-1");
        try (ExecutorService executor = Executors.newFixedThreadPool(6)) {
            List<Future<RecordSnapshot>> futures = new ArrayList<>();
            for (int index = 0; index < 6; index++) futures.add(executor.submit(() -> finalizeRun(calculated, "same-finalization")));
            for (Future<RecordSnapshot> future : futures) {
                RecordSnapshot result = future.get(30, TimeUnit.SECONDS);
                assertThat(result.id()).isEqualTo(calculated.id());
                assertThat(result.revision()).isEqualTo(2);
            }
        }
        assertThat(count("payroll_settlement")).isEqualTo(1);
        assertThat(count("payroll_documents")).isEqualTo(1);
        assertThat(count("payroll_payment_job")).isEqualTo(4);
        problem("RUN_NOT_CALCULATED", () -> registry.finalizeRun(client, project, calculated.id(), 2, ACTOR, "another-finalization"));
        problem("PERIOD_ALREADY_SETTLED", () -> report(employee.id()));
        problem("PERIOD_ALREADY_SETTLED", () -> calculate(employee.id(), "another-calculation"));
    }

    @Test void anotherRunForTheSameEmployeeAndMonthCannotBeFinalizedTwice() {
        RecordSnapshot employee = employee("employee", "1234567890", CompensationType.FIXED, 3_000_000);
        report(employee.id());
        RecordSnapshot first = calculate(employee.id(), "calculate-1");
        RecordSnapshot second = calculate(employee.id(), "calculate-2");
        finalizeRun(first, "finalize-1");
        problem("PERIOD_ALREADY_SETTLED", () -> finalizeRun(second, "finalize-2"));
        assertThat(count("payroll_settlement")).isEqualTo(1);
        assertThat(count("payroll_documents")).isEqualTo(1);
        assertThat(count("payroll_payment_job")).isEqualTo(4);
        assertThat(run(registry.read(client, project, "RUN", second.id())).state()).isEqualTo("CALCULATED");
    }

    @Test void idempotencyAndRevisionChecksArePersistedAndTenantScoped() {
        EmployeeDetails details = employeeDetails("employee", "1234567890", CompensationType.FIXED, 3_000_000);
        RecordSnapshot employee = registry.createEmployee(client, project, details, ACTOR, "employee-1");
        RecordSnapshot replay = registry.createEmployee(client, project, details, ACTOR, "employee-1");
        assertThat(replay).isEqualTo(employee);
        assertThat(registry.list(client, project, "EMPLOYEE", null, null, null, 100, 0)).hasSize(1);
        problem("IDEMPOTENCY_KEY_REUSED", () -> registry.createEmployee(client, project,
                employeeDetails("employee", "1234567890", CompensationType.FIXED, 4_000_000), ACTOR, "employee-1"));
        problem("REVISION_CONFLICT", () -> registry.updateEmployee(client, project, employee.id(), 0, details, ACTOR, "wrong-revision"));
        UUID stranger = UUID.randomUUID();
        problem("EMPLOYEE_NOT_FOUND", () -> registry.read(stranger, project, "EMPLOYEE", employee.id()));
        problem("PROJECT_NOT_FOUND", () -> registry.list(stranger, project, "EMPLOYEE", null, null, null, 100, 0));
        problem("EMPLOYEE_NOT_FOUND", () -> registry.read(client, UUID.randomUUID(), "EMPLOYEE", employee.id()));
        assertThat(registry.list(stranger, null, "PROJECT", null, null, null, 100, 0)).isEmpty();
    }

    @Test void concurrentEmployeeCreationWithTheSameKeyDoesNotDuplicatePayrollIdentity() throws Exception {
        EmployeeDetails details = employeeDetails("employee", "1234567890", CompensationType.FIXED, 3_000_000);
        List<UUID> employeeIds = new ArrayList<>();
        try (ExecutorService executor = Executors.newFixedThreadPool(6)) {
            List<Future<RecordSnapshot>> futures = new ArrayList<>();
            for (int index = 0; index < 6; index++) futures.add(executor.submit(() -> registry.createEmployee(client, project, details, ACTOR, "same-employee")));
            for (Future<RecordSnapshot> future : futures) employeeIds.add(future.get(30, TimeUnit.SECONDS).id());
        }
        assertThat(employeeIds).containsOnly(employeeIds.getFirst());
        assertThat(registry.list(client, project, "EMPLOYEE", null, null, null, 100, 0)).hasSize(1);
    }

    @Test void paidTaxProofMustRemainAvailableUntilAtomicFinalization() {
        RecordSnapshot employee = employee("employee", "1234567890", CompensationType.FIXED, 3_000_000);
        PayrollDocumentMetadata proof = evidence(employee.id());
        registry.report(client, project, employee.id(), OCTOBER, 0,
                monthly("MONTHLY", fixed(3_000_000), new WorkSummary(9_600, 9_600, 0, 0, 1_000_000, null, null),
                        new AlreadyPaidTaxes(180_000, 50_000, 220_000), List.of(proof.id()), "proof-report"), ACTOR, "report-with-proof");
        RecordSnapshot calculated = calculate(employee.id(), "calculate-1");
        documents.revoke(client, project, proof.id(), 1, ACTOR);
        problem("INVALID_TAX_EVIDENCE", () -> finalizeRun(calculated, "finalize-revoked-proof"));
        assertThat(count("payroll_settlement")).isZero();
        assertThat(count("payroll_payment_job")).isZero();
        assertThat(documents.read(client, project, proof.id()).state()).isEqualTo(DocumentState.REVOKED);
        assertThat(run(registry.read(client, project, "RUN", calculated.id())).state()).isEqualTo("CALCULATED");
    }

    @Test void unsupportedTaxYearAndPaidTaxExceedingAccrualCannotProduceRuns() {
        RecordSnapshot employee = employee("employee", "1234567890", CompensationType.FIXED, 3_000_000);
        PayrollDocumentMetadata proof = evidence(employee.id());
        registry.report(client, project, employee.id(), OCTOBER, 0,
                monthly("MONTHLY", fixed(3_000_000), new WorkSummary(9_600, 9_600, 0, 0, 0, null, null),
                        new AlreadyPaidTaxes(540_001, 0, 0), List.of(proof.id()), "excess-paid"), ACTOR, "excess-paid-report");
        problem("PAID_TAX_EXCEEDS_ACCRUAL", () -> calculate(employee.id(), "calculate-excess"));
        YearMonth unsupported = YearMonth.of(2027, 1);
        MonthlyReport nextYear = new MonthlyReport(unsupported, "MONTHLY", fixed(3_000_000),
                new WorkSummary(9_600, 9_600, 0, 0, 0, null, null), null, List.of(), "next-year");
        problem("TAX_POLICY_UNAVAILABLE", () -> registry.report(client, project, employee.id(), unsupported, 0, nextYear, ACTOR, "unknown-policy"));
        assertThat(registry.list(client, project, "RUN", null, null, null, 100, 0)).isEmpty();
    }

    @Test void noEarningsCreatesNoZeroAmountPaymentInstructions() {
        RecordSnapshot employee = employee("employee", "1234567890", CompensationType.FIXED, 3_000_000);
        registry.report(client, project, employee.id(), OCTOBER, 0,
                monthly("MONTHLY", fixed(3_000_000), new WorkSummary(0, 9_600, 0, 0, 0, null, null), null, List.of(), "unpaid-month"), ACTOR, "unpaid-report");
        RecordSnapshot finalized = finalizeRun(calculate(employee.id(), "calculate-zero"), "finalize-zero");
        assertThat(run(finalized).totals().grossMinor()).isZero();
        assertThat(registry.payments(client, project, finalized.id())).isEmpty();
        assertThat(count("payroll_settlement")).isEqualTo(1);
    }

    @Test void dedicatedCompensationChangeIsIdempotentAndHourlyCalculationRetainsItsSnapshot() {
        RecordSnapshot employee = employee("employee", "1234567890", CompensationType.FIXED, 3_000_000);
        Compensation hourly = new Compensation(CompensationType.HOURLY, 20_000);
        RecordSnapshot updated = registry.compensation(client, project, employee.id(), 1, hourly, ACTOR, "hourly-rate");
        assertThat(updated.revision()).isEqualTo(2);
        assertThat(registry.compensation(client, project, employee.id(), 1, hourly, ACTOR, "hourly-rate")).isEqualTo(updated);
        problem("IDEMPOTENCY_KEY_REUSED", () -> registry.compensation(client, project, employee.id(), 1,
                new Compensation(CompensationType.HOURLY, 25_000), ACTOR, "hourly-rate"));
        problem("REVISION_CONFLICT", () -> registry.compensation(client, project, employee.id(), 1, hourly, ACTOR, "stale-rate"));
        registry.report(client, project, employee.id(), OCTOBER, 0,
                monthly("MONTHLY", hourly, new WorkSummary(9_600, 9_600, 0, 0, 0, null, null), null, List.of(), "hourly-report"),
                ACTOR, "hourly-report");
        RecordSnapshot calculated = calculate(employee.id(), "calculate-hourly");
        PayrollRun snapshot = run(calculated);
        assertThat(snapshot.lines().getFirst().employee().compensation()).isEqualTo(hourly);
        assertThat(snapshot.lines().getFirst().report().appliedCompensation()).isEqualTo(hourly);
        assertThat(snapshot.lines().getFirst().employeeRevision()).isEqualTo(2);
        assertThat(snapshot.totals().grossMinor()).isEqualTo(3_200_000);
        registry.compensation(client, project, employee.id(), 2, new Compensation(CompensationType.HOURLY, 25_000), ACTOR, "later-rate");
        PayrollRun persisted = run(registry.read(client, project, "RUN", calculated.id()));
        assertThat(persisted.lines().getFirst().employee().compensation()).isEqualTo(hourly);
        assertThat(persisted.totals().grossMinor()).isEqualTo(3_200_000);
        problem("REVISION_CONFLICT", () -> finalizeRun(calculated, "finalize-old-hourly-rate"));
    }

    @Test void reportBatchSavesTwoEmployeesAndReplaysImmutableResultsWithoutRepeatingWrites() {
        RecordSnapshot first = employee("first", "1234567890", CompensationType.FIXED, 3_000_000);
        RecordSnapshot second = employee("second", "2234567890", CompensationType.FIXED, 4_000_000);
        WorkSummary work = new WorkSummary(9_600, 9_600, 0, 0, 0, null, null);
        PayrollCommands.Reports batch = new PayrollCommands.Reports(List.of(
                new PayrollCommands.ReportItem(first.id(), 0L, monthly("MONTHLY", fixed(3_000_000), work, null, List.of(), "first-report")),
                new PayrollCommands.ReportItem(second.id(), 0L, monthly("MONTHLY", fixed(4_000_000), work, null, List.of(), "second-report"))));
        PayrollCommands.ReportResults saved = registry.reports(client, project, batch, ACTOR, "monthly-batch");
        assertThat(saved.reports()).hasSize(2).allSatisfy(record -> assertThat(record.revision()).isEqualTo(1));
        int receipts = count("payroll_receipt");
        int audits = count("payroll_audit");
        PayrollCommands.ReportResults replay = registry.reports(client, project, batch, ACTOR, "monthly-batch");
        assertThat(replay).isEqualTo(saved);
        assertThat(count("payroll_receipt")).isEqualTo(receipts);
        assertThat(count("payroll_audit")).isEqualTo(audits);
        assertThat(registry.list(client, project, "MONTH_REPORT", null, null, null, 100, 0)).hasSize(2);
        assertThatThrownBy(() -> saved.reports().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> replay.reports().clear()).isInstanceOf(UnsupportedOperationException.class);

        PayrollCommands.Reports changed = new PayrollCommands.Reports(List.of(
                new PayrollCommands.ReportItem(first.id(), 0L, monthly("MONTHLY", fixed(3_000_000),
                        new WorkSummary(9_600, 9_600, 1, 0, 0, null, null), null, List.of(), "first-report")),
                batch.reports().get(1)));
        problem("IDEMPOTENCY_KEY_REUSED", () -> registry.reports(client, project, changed, ACTOR, "monthly-batch"));
        RecordSnapshot calculated = registry.calculate(client, project,
                new PayrollCommands.Calculate(OCTOBER, OCTOBER.atEndOfMonth(), "REG-BATCH", List.of(first.id(), second.id())), ACTOR, "calculate-batch");
        PayrollRun snapshot = run(calculated);
        assertThat(snapshot.lines()).hasSize(2);
        assertThat(snapshot.totals().grossMinor()).isEqualTo(7_000_000);
        registry.compensation(client, project, first.id(), 1, fixed(5_000_000), ACTOR, "changed-live-default");
        assertThat(run(registry.read(client, project, "RUN", calculated.id())).totals().grossMinor()).isEqualTo(7_000_000);
        assertThat(json.read(saved.reports().getFirst().data(), MonthlyReport.class).appliedCompensation().rateMinor()).isEqualTo(3_000_000);
    }

    @Test void oneInvalidBatchItemRollsBackEveryReportAuditAndReceiptAndTheKeyCanBeRetried() {
        RecordSnapshot first = employee("first", "1234567890", CompensationType.FIXED, 3_000_000);
        RecordSnapshot second = employee("second", "2234567890", CompensationType.FIXED, 4_000_000);
        MonthlyReport validFirst = monthly("MONTHLY", fixed(3_000_000),
                new WorkSummary(9_600, 9_600, 0, 0, 0, null, null), null, List.of(), "first-report");
        MonthlyReport invalidSecond = monthly("MONTHLY", fixed(4_000_000),
                new WorkSummary(9_600, 9_600, 0, 0, 0, 4_000_001L, null), null, List.of(), "second-report");
        PayrollCommands.Reports invalidBatch = new PayrollCommands.Reports(List.of(
                new PayrollCommands.ReportItem(first.id(), 0L, validFirst),
                new PayrollCommands.ReportItem(second.id(), 0L, invalidSecond)));
        int receipts = count("payroll_receipt");
        int audits = count("payroll_audit");
        problem("GROSS_AMOUNT_MISMATCH", () -> registry.reports(client, project, invalidBatch, ACTOR, "retryable-batch"));
        assertThat(registry.list(client, project, "MONTH_REPORT", null, null, null, 100, 0)).isEmpty();
        assertThat(count("payroll_receipt")).isEqualTo(receipts);
        assertThat(count("payroll_audit")).isEqualTo(audits);
        assertThat(count("payroll_record")).isEqualTo(3);
        PayrollCommands.Reports correctedBatch = new PayrollCommands.Reports(List.of(
                new PayrollCommands.ReportItem(first.id(), 0L, validFirst),
                new PayrollCommands.ReportItem(second.id(), 0L, monthly("MONTHLY", fixed(4_000_000),
                        new WorkSummary(9_600, 9_600, 0, 0, 0, 4_000_000L, null), null, List.of(), "second-report"))));
        assertThat(registry.reports(client, project, correctedBatch, ACTOR, "retryable-batch").reports()).hasSize(2);
    }

    @Test void terminationMonthPaysFinalSalaryUsingMonthlyTaxProfileAndRejectsTheFollowingMonth() {
        EmployeeDetails terminated = employmentDetails(employeeDetails("terminated", "1234567890", CompensationType.FIXED, 1_200_000),
                LocalDate.of(2020, 1, 1), OCTOBER.atDay(15), false);
        RecordSnapshot employee = registry.createEmployee(client, project, terminated, ACTOR, "terminated-employee");
        EmployeeTaxProfile partialMonth = new EmployeeTaxProfile(ContributionCategory.STANDARD, true, false, true, null, null);
        MonthlyReport lastMonth = new MonthlyReport(OCTOBER, "MONTHLY", fixed(1_200_000),
                new WorkSummary(2_400, 9_600, 0, 0, 0, null, null), null, List.of(), "final-salary-report", partialMonth);
        registry.report(client, project, employee.id(), OCTOBER, 0, lastMonth, ACTOR, "final-salary-report");
        PayrollRun calculated = run(calculate(employee.id(), "termination-calculation"));
        assertThat(calculated.lines().getFirst().employee().active()).isFalse();
        assertThat(calculated.lines().getFirst().report().appliedTaxProfile()).isEqualTo(partialMonth);
        assertThat(calculated.lines().getFirst().calculation().employerContributionBaseMinor()).isEqualTo(300_000);
        assertThat(calculated.totals().contributionMinor()).isEqualTo(66_000);
        assertThat(calculated.totals().netMinor()).isEqualTo(231_000);
        RecordSnapshot record = registry.list(client, project, "RUN", null, null, null, 100, 0).getFirst();
        RecordSnapshot finalized = finalizeRun(record, "termination-finalization");
        assertThat(run(finalized).state()).isEqualTo("FINALIZED");
        assertThat(registry.payments(client, project, finalized.id())).hasSize(4);
        YearMonth november = YearMonth.of(2026, 11);
        MonthlyReport laterMonth = new MonthlyReport(november, "MONTHLY", fixed(1_200_000),
                new WorkSummary(9_600, 9_600, 0, 0, 0, null, null), null, List.of(), "post-termination", partialMonth);
        problem("PERIOD_OUTSIDE_EMPLOYMENT", () -> registry.report(client, project, employee.id(), november, 0, laterMonth, ACTOR, "post-termination-report"));
        problem("EMPLOYEE_INACTIVE_OR_OUTSIDE_PERIOD", () -> registry.calculate(client, project,
                new PayrollCommands.Calculate(november, november.atEndOfMonth(), "REG-NOV", List.of(employee.id())), ACTOR, "post-termination-run"));
    }

    @Test void automaticEmployeeSelectionSkipsFutureHireAndEarlierTermination() {
        RecordSnapshot employed = employee("current", "1234567890", CompensationType.FIXED, 3_000_000);
        EmployeeDetails future = employmentDetails(employeeDetails("future", "2234567890", CompensationType.FIXED, 3_000_000),
                LocalDate.of(2026, 11, 1), null, true);
        registry.createEmployee(client, project, future, ACTOR, "future-employee");
        EmployeeDetails earlier = employmentDetails(employeeDetails("earlier", "3234567890", CompensationType.FIXED, 3_000_000),
                LocalDate.of(2020, 1, 1), LocalDate.of(2026, 9, 30), false);
        registry.createEmployee(client, project, earlier, ACTOR, "earlier-employee");
        report(employed.id());
        RecordSnapshot calculated = registry.calculate(client, project,
                new PayrollCommands.Calculate(OCTOBER, OCTOBER.atEndOfMonth(), "REG-AUTO", List.of()), ACTOR, "automatic-selection");
        PayrollRun snapshot = run(calculated);
        assertThat(snapshot.lines()).extracting(line -> line.employeeId()).containsExactly(employed.id());
        assertThat(snapshot.totals().grossMinor()).isEqualTo(3_000_000);
        assertThat(registry.list(client, project, "EMPLOYEE", null, null, null, 100, 0)).hasSize(3);
        assertThat(run(finalizeRun(calculated, "automatic-finalization")).state()).isEqualTo("FINALIZED");
    }

    private RecordSnapshot employee(String external, String taxId, CompensationType type, long rate) {
        return registry.createEmployee(client, project, employeeDetails(external, taxId, type, rate), ACTOR, "create-" + external);
    }

    private EmployeeDetails employeeDetails(String external, String taxId, CompensationType type, long rate) {
        return new EmployeeDetails(external, null, "E-" + external, "Іван Петренко", taxId,
                LocalDate.of(1990, 1, 1), LocalDate.of(2020, 1, 1), null, "Engineering", "Engineer", IBAN,
                "Test bank", "bank-employee-" + external, null, null, new Compensation(type, rate), EmployeeTaxProfile.standard(), true);
    }

    private EmployeeDetails employmentDetails(EmployeeDetails person, LocalDate hired, LocalDate terminated, boolean active) {
        return new EmployeeDetails(person.externalReference(), person.userId(), person.employeeNumber(), person.fullName(), person.taxId(),
                person.birthDate(), hired, terminated, person.department(), person.position(), person.recipientIban(), person.bankName(),
                person.bankEmployeeReference(), person.cardId(), person.storedCardToken(), person.compensation(), person.taxProfile(), active);
    }

    private ProjectDetails projectDetails(String contract) {
        Payee pit = new Payee("Tax authority", "12345678", IBAN, "Treasury", "11010100");
        Payee military = new Payee("Tax authority", "12345678", IBAN, "Treasury", "11011000");
        Payee contribution = new Payee("Tax authority", "12345678", IBAN, "Treasury", null);
        return new ProjectDetails("ТОВ Приклад", "87654321", "TEST", "bank-project-1", contract,
                LocalDate.of(2020, 1, 1), UUID.fromString("22222222-2222-2222-2222-222222222222"), null, null, pit, military, contribution);
    }

    private void report(UUID employee) {
        registry.report(client, project, employee, OCTOBER, 0,
                monthly("MONTHLY", fixed(3_000_000), new WorkSummary(9_600, 9_600, 0, 0, 0, null, null), null, List.of(), "monthly-report"),
                ACTOR, "report-" + employee + "-" + UUID.randomUUID());
    }

    private MonthlyReport monthly(String basis, Compensation compensation, WorkSummary work, AlreadyPaidTaxes paid,
                                  List<UUID> proof, String reference) {
        return new MonthlyReport(OCTOBER, basis, compensation, work, paid, proof, reference);
    }

    private Compensation fixed(long amount) { return new Compensation(CompensationType.FIXED, amount); }

    private RecordSnapshot calculate(UUID employee, String key) {
        return registry.calculate(client, project, new PayrollCommands.Calculate(OCTOBER, OCTOBER.atEndOfMonth(), "REG-" + key, List.of(employee)), ACTOR, key);
    }

    private RecordSnapshot finalizeRun(RecordSnapshot calculated, String key) {
        return registry.finalizeRun(client, project, calculated.id(), calculated.revision(), ACTOR, key);
    }

    private PayrollRun run(RecordSnapshot record) { return json.read(record.data(), PayrollRun.class); }

    private PayrollDocumentMetadata evidence(UUID employee) {
        return documents.upload(client, project, null, employee, DocumentType.TAX_EVIDENCE, "tax-paid.csv", "text/csv",
                "type,paid\nPIT,1800.00\n".getBytes(StandardCharsets.UTF_8), null, "tax-evidence-1", OCTOBER.atDay(10), ACTOR);
    }

    private int count(String table) { return jdbc.queryForObject("select count(*) from " + table, Integer.class); }

    private void problem(String code, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(PayrollProblem.class, failure -> assertThat(failure.code()).isEqualTo(code));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClock {
        @Bean @Primary Clock workflowClock() { return Clock.fixed(Instant.parse("2026-10-10T12:00:00Z"), ZoneOffset.UTC); }
    }
}
