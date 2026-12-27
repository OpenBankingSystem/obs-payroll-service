package ua.obs.payroll.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.json.JsonMapper;
import ua.obs.payroll.application.PayrollCommands;
import ua.obs.payroll.application.PayrollRegistry;
import ua.obs.payroll.application.access.PayrollAccess;
import ua.obs.payroll.application.access.PayrollIdentity;
import ua.obs.payroll.application.port.PayrollJson;
import ua.obs.payroll.domain.Payee;
import ua.obs.payroll.domain.PayrollProblem;
import ua.obs.payroll.domain.ProjectDetails;
import ua.obs.payroll.domain.RecordSnapshot;
import ua.obs.payroll.domain.TimeEntry;
import ua.obs.payroll.domain.AlreadyPaidTaxes;
import ua.obs.payroll.domain.MonthlyReport;
import ua.obs.payroll.domain.EmployeeDetails;
import ua.obs.payroll.domain.tax.EmployeeTaxProfile;
import ua.obs.payroll.domain.compensation.Compensation;
import ua.obs.payroll.domain.compensation.CompensationType;
import ua.obs.payroll.domain.compensation.WorkSummary;
import ua.obs.payroll.infrastructure.persistence.JacksonPayrollJson;
import ua.obs.payroll.web.security.HttpSecurityConfiguration;
import ua.obs.payroll.web.security.WorkloadProperties;

@ExtendWith(SpringExtension.class)
@WebAppConfiguration
@ContextConfiguration(classes = {HttpSecurityConfiguration.class, PayrollController.class, PayrollErrors.class,
        PayrollControllerTest.TestConfiguration.class})
class PayrollControllerTest {
    private static final UUID CLIENT = UUID.fromString("01900000-0000-7000-8000-000000000001");
    private static final UUID PROJECT = UUID.fromString("01900000-0000-7000-8000-000000000002");
    private static final UUID EMPLOYEE = UUID.fromString("01900000-0000-7000-8000-000000000003");
    private static final UUID RUN = UUID.fromString("01900000-0000-7000-8000-000000000004");
    private static final PayrollIdentity IDENTITY = new PayrollIdentity(CLIENT, CLIENT, CLIENT, CLIENT);
    private static final String ACTOR = "user:" + CLIENT + ":" + CLIENT;
    private static final String CRM = "spiffe://payroll.test/crm";
    private static final String READER = "spiffe://payroll.test/reader";
    private static final String WRITER = "spiffe://payroll.test/writer";
    private static final String PUBLIC = "/api/v1/payroll/projects";
    private static final String CRM_PATH = "/crm/v1/clients/" + CLIENT + "/payroll/projects";
    private static final String INTERNAL = "/internal/v1/clients/" + CLIENT + "/payroll/projects";
    private static final Instant NOW = Instant.parse("2026-10-10T12:00:00Z");
    private static final ProjectDetails DETAILS = projectDetails();
    @Autowired private WebApplicationContext context;
    @Autowired private PayrollRegistry registry;
    @Autowired private PayrollAccess access;
    @Autowired private PayrollJson json;
    private MockMvc mvc;

    @BeforeEach void setup() {
        reset(registry, access);
        when(access.authenticate("valid")).thenReturn(IDENTITY);
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test void publicReadsUseAuthClientAndProjectScopedReadPermission() throws Exception {
        when(registry.read(CLIENT, PROJECT, "PROJECT", PROJECT)).thenReturn(project());
        mvc.perform(bearer(get(PUBLIC + "/" + PROJECT)).param("clientId", UUID.randomUUID().toString())
                        .header("X-Client-Id", "foreign").header("X-User-Id", "foreign"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(PROJECT.toString()))
                .andExpect(jsonPath("$.details.legalName").value("ТОВ Приклад"));
        verify(access).require(IDENTITY, "READ", "PAYROLL_PROJECT", PROJECT.toString());
        verify(registry).read(CLIENT, PROJECT, "PROJECT", PROJECT);
    }

    @Test void projectCreationRequiresAnIdempotencyKeyAndUsesResolvedActor() throws Exception {
        mvc.perform(bearer(post(PUBLIC)).contentType(MediaType.APPLICATION_JSON).content(json.write(DETAILS)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoInteractions(registry);
        when(registry.createProject(CLIENT, DETAILS, ACTOR, "project-1")).thenReturn(project());
        mvc.perform(bearer(post(PUBLIC)).header("Idempotency-Key", "project-1")
                        .contentType(MediaType.APPLICATION_JSON).content(json.write(DETAILS)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.revision").value(1));
        verify(access).require(IDENTITY, "MANAGE", "PAYROLL_PROJECT", "*");
        verify(registry).createProject(CLIENT, DETAILS, ACTOR, "project-1");
    }

    @Test void projectUpdatesRequireAnExplicitRevision() throws Exception {
        mvc.perform(bearer(put(PUBLIC + "/" + PROJECT)).header("Idempotency-Key", "edit-1")
                        .contentType(MediaType.APPLICATION_JSON).content(json.write(new PayrollController.Edit<>(null, DETAILS))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("EXPECTED_REVISION_REQUIRED"));
        verifyNoInteractions(registry);
        when(registry.updateProject(CLIENT, PROJECT, 1, DETAILS, ACTOR, "edit-2")).thenReturn(project());
        mvc.perform(bearer(put(PUBLIC + "/" + PROJECT)).header("Idempotency-Key", "edit-2")
                        .contentType(MediaType.APPLICATION_JSON).content(json.write(new PayrollController.Edit<>(1L, DETAILS))))
                .andExpect(status().isOk());
        verify(registry).updateProject(CLIENT, PROJECT, 1, DETAILS, ACTOR, "edit-2");
    }

    @Test void calculationPermissionCannotCreatePaymentDrafts() throws Exception {
        when(registry.calculate(eq(CLIENT), eq(PROJECT), any(), eq(ACTOR), eq("calculate-1"))).thenReturn(project());
        PayrollCommands.Calculate command = new PayrollCommands.Calculate(YearMonth.of(2026, 10),
                LocalDate.of(2026, 10, 31), "ЗП-10", List.of(EMPLOYEE));
        mvc.perform(bearer(post(PUBLIC + "/" + PROJECT + "/runs")).header("Idempotency-Key", "calculate-1")
                        .contentType(MediaType.APPLICATION_JSON).content(json.write(command)))
                .andExpect(status().isOk());
        verify(access).require(IDENTITY, "CALCULATE", "PAYROLL_PROJECT", PROJECT.toString());
        ArgumentCaptor<PayrollCommands.Calculate> request = ArgumentCaptor.forClass(PayrollCommands.Calculate.class);
        verify(registry).calculate(eq(CLIENT), eq(PROJECT), request.capture(), eq(ACTOR), eq("calculate-1"));
        assertThat(request.getValue()).isEqualTo(command);
        reset(registry);
        doThrow(new PayrollProblem(403, "ACCESS_DENIED")).when(access)
                .require(IDENTITY, "CREATE_PAYMENTS", "PAYROLL_PROJECT", PROJECT.toString());
        mvc.perform(bearer(post(PUBLIC + "/" + PROJECT + "/runs/" + RUN + "/finalize"))
                        .header("Idempotency-Key", "finalize-1").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedRevision\":1}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        verifyNoInteractions(registry);
    }

    @Test void missingFinalizationRevisionCannotCreatePaymentJobs() throws Exception {
        mvc.perform(bearer(post(PUBLIC + "/" + PROJECT + "/runs/" + RUN + "/finalize"))
                        .header("Idempotency-Key", "finalize-1").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("EXPECTED_REVISION_REQUIRED"));
        verifyNoInteractions(registry);
    }

    @Test void crmDailyTimeUpdatesUseBoundTenantAndCertificateActor() throws Exception {
        LocalDate date = LocalDate.of(2026, 10, 10);
        TimeEntry entry = new TimeEntry(date, 480, 480, "crm-time-1", "Робочий день");
        RecordSnapshot stored = new RecordSnapshot(RUN, CLIENT, PROJECT, EMPLOYEE, "TIME_ENTRY", date.toString(),
                "crm-time-1", null, 1, json.write(entry), NOW, NOW);
        when(registry.time(CLIENT, PROJECT, EMPLOYEE, date, 0, entry, CRM, "time-1")).thenReturn(stored);
        String path = CRM_PATH + "/" + PROJECT + "/employees/" + EMPLOYEE + "/time-entries/" + date;
        mvc.perform(cert(put(path), CRM).header("Idempotency-Key", "time-1").contentType(MediaType.APPLICATION_JSON)
                        .content(json.write(new PayrollController.Edit<>(0L, entry))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.details.workedMinutes").value(480));
        verify(registry).time(CLIENT, PROJECT, EMPLOYEE, date, 0, entry, CRM, "time-1");
        verifyNoInteractions(access);
    }

    @Test void compensationPatchAcceptsSalaryWithoutReplacingEmployeeIdentity() throws Exception {
        Compensation compensation = new Compensation(CompensationType.FIXED, 2500000);
        EmployeeDetails employee = new EmployeeDetails("crm-employee-1", null, "employee-1", "Іван Приклад", "1234567890",
                null, LocalDate.of(2026, 1, 1), null, "ІТ", "Інженер", "UA713223130000026000999010090", "Банк", null,
                null, null, compensation, EmployeeTaxProfile.standard(), true);
        RecordSnapshot stored = new RecordSnapshot(EMPLOYEE, CLIENT, PROJECT, EMPLOYEE, "EMPLOYEE", null,
                "crm-employee-1", "1234567890", 2, json.write(employee), NOW, NOW);
        when(registry.compensation(CLIENT, PROJECT, EMPLOYEE, 1, compensation, ACTOR, "compensation-1")).thenReturn(stored);
        String path = PUBLIC + "/" + PROJECT + "/employees/" + EMPLOYEE + "/compensation";
        mvc.perform(bearer(patch(path)).header("Idempotency-Key", "compensation-1").contentType(MediaType.APPLICATION_JSON)
                        .content(json.write(new PayrollController.Edit<>(1L, compensation))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.details.compensation.type").value("FIXED"))
                .andExpect(jsonPath("$.details.compensation.rateMinor").value(2500000))
                .andExpect(jsonPath("$.details.taxId").value("1234567890"));
        verify(registry).compensation(CLIENT, PROJECT, EMPLOYEE, 1, compensation, ACTOR, "compensation-1");
        verify(access).require(IDENTITY, "MANAGE", "PAYROLL_PROJECT", PROJECT.toString());
    }

    @Test void crmBulkReportsKeepSingleIdempotencyScopeAndRejectDuplicateEmployees() throws Exception {
        MonthlyReport report = new MonthlyReport(YearMonth.of(2026, 10), "MONTHLY", new Compensation(CompensationType.FIXED, 2500000),
                new WorkSummary(9600, 9600, 0, 0, 0, null, null), AlreadyPaidTaxes.none(), List.of(), "crm-month-1");
        PayrollCommands.ReportItem item = new PayrollCommands.ReportItem(EMPLOYEE, 0L, report);
        PayrollCommands.Reports batch = new PayrollCommands.Reports(List.of(item));
        RecordSnapshot stored = new RecordSnapshot(RUN, CLIENT, PROJECT, EMPLOYEE, "MONTH_REPORT", "2026-10",
                "crm-month-1", null, 1, json.write(report), NOW, NOW);
        when(registry.reports(CLIENT, PROJECT, batch, CRM, "batch-1"))
                .thenReturn(new PayrollCommands.ReportResults(List.of(stored)));
        mvc.perform(cert(put(CRM_PATH + "/" + PROJECT + "/reports"), CRM).header("Idempotency-Key", "batch-1")
                        .contentType(MediaType.APPLICATION_JSON).content(json.write(batch)))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].employeeId").value(EMPLOYEE.toString()));
        verify(registry).reports(CLIENT, PROJECT, batch, CRM, "batch-1");
        reset(registry);
        String duplicate = "{\"reports\":[" + json.write(item) + "," + json.write(item) + "]}";
        mvc.perform(cert(put(CRM_PATH + "/" + PROJECT + "/reports"), CRM).header("Idempotency-Key", "batch-2")
                        .contentType(MediaType.APPLICATION_JSON).content(duplicate))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(registry, access);
    }

    @Test void crmMonthlySummaryPreservesRateBonusAndGrossNetClaims() throws Exception {
        YearMonth period = YearMonth.of(2026, 10);
        MonthlyReport report = new MonthlyReport(period, "MONTHLY", new Compensation(CompensationType.HOURLY, 25000),
                new WorkSummary(9600, 10560, 500000, 0, 0, 4500000L, 3465000L),
                AlreadyPaidTaxes.none(), List.of(), "crm-month-1");
        RecordSnapshot stored = new RecordSnapshot(RUN, CLIENT, PROJECT, EMPLOYEE, "MONTH_REPORT", period.toString(),
                "crm-month-1", null, 1, json.write(report), NOW, NOW);
        when(registry.report(CLIENT, PROJECT, EMPLOYEE, period, 0, report, CRM, "month-1")).thenReturn(stored);
        String path = CRM_PATH + "/" + PROJECT + "/employees/" + EMPLOYEE + "/reports/" + period;
        mvc.perform(cert(put(path), CRM).header("Idempotency-Key", "month-1").contentType(MediaType.APPLICATION_JSON)
                        .content(json.write(new PayrollController.Edit<>(0L, report))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.details.appliedCompensation.type").value("HOURLY"))
                .andExpect(jsonPath("$.details.work.bonusMinor").value(500000))
                .andExpect(jsonPath("$.details.work.claimedGrossMinor").value(4500000))
                .andExpect(jsonPath("$.details.work.claimedNetMinor").value(3465000));
        verify(registry).report(CLIENT, PROJECT, EMPLOYEE, period, 0, report, CRM, "month-1");
        verifyNoInteractions(access);
    }

    @Test void crmCannotChooseForeignClientsEvenWithSpoofedHeaderAndBearer() throws Exception {
        String foreign = CRM_PATH.replace(CLIENT.toString(), UUID.randomUUID().toString());
        mvc.perform(cert(get(foreign), CRM).header("Authorization", "Bearer valid").header("X-Client-Id", CLIENT))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CRM_CLIENT_ACCESS_DENIED"));
        mvc.perform(get(CRM_PATH).header("Authorization", "Bearer valid").header("X-Workload-Identity", CRM))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(registry, access);
    }

    @Test void internalReadersCannotMutatePayrollProjects() throws Exception {
        when(registry.read(CLIENT, PROJECT, "PROJECT", PROJECT)).thenReturn(project());
        mvc.perform(cert(get(INTERNAL + "/" + PROJECT), READER)).andExpect(status().isOk());
        reset(registry);
        mvc.perform(cert(post(INTERNAL), READER).header("Idempotency-Key", "create-1")
                        .contentType(MediaType.APPLICATION_JSON).content(json.write(DETAILS)))
                .andExpect(status().isForbidden());
        verifyNoInteractions(registry, access);
    }

    @Test void reversedDailyDateRangeAndMalformedIdsAreRejected() throws Exception {
        mvc.perform(bearer(get(PUBLIC + "/" + PROJECT + "/employees/" + EMPLOYEE + "/time-entries"))
                        .param("from", "2026-10-10").param("to", "2026-10-01"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_DATE_RANGE"));
        mvc.perform(bearer(get(PUBLIC + "/not-a-uuid"))).andExpect(status().isBadRequest());
        verifyNoInteractions(registry);
    }

    @Test void foreignProjectErrorPreservesStatusAndDoesNotExposeInternalDetails() throws Exception {
        when(registry.read(CLIENT, PROJECT, "PROJECT", PROJECT))
                .thenThrow(new PayrollProblem(404, "PROJECT_NOT_FOUND", "private database details"));
        mvc.perform(bearer(get(PUBLIC + "/" + PROJECT))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PROJECT_NOT_FOUND")).andExpect(jsonPath("$.message").doesNotExist());
    }

    private RecordSnapshot project() {
        return new RecordSnapshot(PROJECT, CLIENT, PROJECT, null, "PROJECT", null, null, DETAILS.legalTaxId(),
                1, json.write(DETAILS), NOW, NOW);
    }
    private static ProjectDetails projectDetails() {
        Payee treasury = new Payee("Казначейство", "12345678", "UA713223130000026000999010090", "Банк", "11010100");
        return new ProjectDetails("ТОВ Приклад", "12345678", "BANK_A", "bank-project-1", "ЗП-2026",
                LocalDate.of(2026, 1, 1), CLIENT, null, null, treasury, treasury,
                new Payee("ЄСВ", "12345678", treasury.iban(), treasury.bankName(), null));
    }
    private static MockHttpServletRequestBuilder bearer(MockHttpServletRequestBuilder request) { return request.header("Authorization", "Bearer valid"); }
    private static MockHttpServletRequestBuilder cert(MockHttpServletRequestBuilder request, String identity) throws Exception {
        X509Certificate certificate = mock(X509Certificate.class);
        when(certificate.getSubjectAlternativeNames()).thenReturn(List.of(List.of(6, identity)));
        return request.secure(true).requestAttr("jakarta.servlet.request.X509Certificate", new X509Certificate[] {certificate});
    }
    private static MockHttpServletRequestBuilder get(String path) { return org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path).servletPath(path); }
    private static MockHttpServletRequestBuilder post(String path) { return org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path).servletPath(path); }
    private static MockHttpServletRequestBuilder put(String path) { return org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(path).servletPath(path); }
    private static MockHttpServletRequestBuilder patch(String path) { return org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(path).servletPath(path); }

    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods = false)
    @EnableWebMvc @EnableWebSecurity
    static class TestConfiguration {
        @Bean ua.obs.payroll.audit.ServiceAudit auditEvents() { return mock(ua.obs.payroll.audit.ServiceAudit.class); }
        @Bean PayrollRegistry registry() { return mock(PayrollRegistry.class); }
        @Bean PayrollAccess access() { return mock(PayrollAccess.class); }
        @Bean PayrollJson json() { return new JacksonPayrollJson(JsonMapper.builder().findAndAddModules().build()); }
        @Bean @Primary WorkloadProperties workloads() { return new WorkloadProperties(Set.of(READER), Set.of(WRITER), Map.of(CRM, Set.of(CLIENT))); }
    }
}
