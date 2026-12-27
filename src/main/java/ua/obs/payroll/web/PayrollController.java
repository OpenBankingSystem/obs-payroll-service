package ua.obs.payroll.web;

import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ua.obs.payroll.application.PayrollCommands;
import ua.obs.payroll.application.PayrollRegistry;
import ua.obs.payroll.application.access.*;
import ua.obs.payroll.application.payment.PaymentJob;
import ua.obs.payroll.application.port.PayrollJson;
import ua.obs.payroll.domain.*;
import ua.obs.payroll.web.security.WorkloadIdentity;

@RestController
@RequestMapping({"/api/v1/payroll/projects","/internal/v1/clients/{clientId}/payroll/projects","/crm/v1/clients/{clientId}/payroll/projects"})
public class PayrollController {
    private final PayrollRegistry registry;
    private final PayrollAccess access;
    private final PayrollJson json;
    public PayrollController(PayrollRegistry registry,PayrollAccess access,PayrollJson json) { this.registry=registry;this.access=access;this.json=json; }
    public record Edit<T>(Long expectedRevision,T details) { }
    public record Finalize(Long expectedRevision) { }
    public record RecordResponse(UUID id,UUID projectId,UUID employeeId,String kind,long revision,Object details,Instant createdAt,Instant updatedAt) { }
    public record PaymentResponse(UUID id,UUID runId,UUID lineId,String kind,long amountMinor,UUID paymentId,Long paymentRevision,
            String paymentState,String deliveryState,int attempts,String lastError,Instant nextAttemptAt) { }
    private record Scope(UUID clientId,String actor) { }

    @PostMapping
    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_PROJECT_CREATED",operation="CREATE",resourceType="PAYROLL_PROJECT")
    public RecordResponse create(@AuthenticationPrincipal Object principal,@PathVariable(required=false) UUID clientId,
            @RequestHeader("Idempotency-Key") String key,@RequestBody ProjectDetails request) {
        Scope scope=scope(principal,clientId,"MANAGE",null);return response(registry.createProject(scope.clientId(),request,scope.actor(),key));
    }
    @GetMapping
    public List<RecordResponse> projects(@AuthenticationPrincipal Object principal,@PathVariable(required=false) UUID clientId,
            @RequestParam(defaultValue="100") int size,@RequestParam(defaultValue="0") int page) {
        Scope scope=scope(principal,clientId,"READ",null);return registry.list(scope.clientId(),null,"PROJECT",null,null,null,size,page).stream().map(this::response).toList();
    }
    @GetMapping("/{projectId}")
    public RecordResponse project(@AuthenticationPrincipal Object principal,@PathVariable(required=false) UUID clientId,@PathVariable UUID projectId) {
        Scope scope=scope(principal,clientId,"READ",projectId);return response(registry.read(scope.clientId(),projectId,"PROJECT",projectId));
    }
    @PutMapping("/{projectId}")
    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_PROJECT_UPDATED",operation="UPDATE",resourceType="PAYROLL_PROJECT",resourceIndex=2)
    public RecordResponse project(@AuthenticationPrincipal Object principal,@PathVariable(required=false) UUID clientId,@PathVariable UUID projectId,
            @RequestHeader("Idempotency-Key") String key,@RequestBody Edit<ProjectDetails> request) {
        Scope scope=scope(principal,clientId,"MANAGE",projectId);return response(registry.updateProject(scope.clientId(),projectId,revision(request.expectedRevision()),required(request.details()),scope.actor(),key));
    }
    @PostMapping("/{projectId}/employees")
    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_EMPLOYEE_CHANGED",operation="UPDATE",resourceType="PAYROLL_EMPLOYEE",resourceIndex=3)
    public RecordResponse employee(@AuthenticationPrincipal Object principal,@PathVariable(required=false) UUID clientId,@PathVariable UUID projectId,
            @RequestHeader("Idempotency-Key") String key,@RequestBody EmployeeDetails request) {
        Scope scope=scope(principal,clientId,"MANAGE",projectId);return response(registry.createEmployee(scope.clientId(),projectId,request,scope.actor(),key));
    }
    @PutMapping("/{projectId}/employees/{employeeId}")
    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_EMPLOYEE_CHANGED",operation="UPDATE",resourceType="PAYROLL_EMPLOYEE",resourceIndex=3)
    public RecordResponse employee(@AuthenticationPrincipal Object principal,@PathVariable(required=false) UUID clientId,@PathVariable UUID projectId,@PathVariable UUID employeeId,
            @RequestHeader("Idempotency-Key") String key,@RequestBody Edit<EmployeeDetails> request) {
        Scope scope=scope(principal,clientId,"MANAGE",projectId);return response(registry.updateEmployee(scope.clientId(),projectId,employeeId,revision(request.expectedRevision()),required(request.details()),scope.actor(),key));
    }
    @PatchMapping("/{projectId}/employees/{employeeId}/compensation")
    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_COMPENSATION_CHANGED",operation="UPDATE",resourceType="PAYROLL_EMPLOYEE",resourceIndex=3)
    public RecordResponse compensation(@AuthenticationPrincipal Object principal,@PathVariable(required=false) UUID clientId,@PathVariable UUID projectId,@PathVariable UUID employeeId,
            @RequestHeader("Idempotency-Key") String key,@RequestBody Edit<ua.obs.payroll.domain.compensation.Compensation> request) {
        Scope scope=scope(principal,clientId,"MANAGE",projectId);
        return response(registry.compensation(scope.clientId(),projectId,employeeId,revision(request.expectedRevision()),required(request.details()),scope.actor(),key));
    }
    @PutMapping("/{projectId}/reports")
    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_REPORTS_UPDATED",operation="UPDATE",resourceType="PAYROLL_PROJECT",resourceIndex=2)
    public List<RecordResponse> batchReports(@AuthenticationPrincipal Object principal,@PathVariable(required=false) UUID clientId,@PathVariable UUID projectId,
            @RequestHeader("Idempotency-Key") String key,@RequestBody PayrollCommands.Reports request) {
        Scope scope=scope(principal,clientId,"MANAGE",projectId);
        return registry.reports(scope.clientId(),projectId,request,scope.actor(),key).reports().stream().map(this::response).toList();
    }
    @GetMapping("/{projectId}/employees")
    public List<RecordResponse> employees(@AuthenticationPrincipal Object principal,@PathVariable(required=false) UUID clientId,@PathVariable UUID projectId,
            @RequestParam(defaultValue="100") int size,@RequestParam(defaultValue="0") int page) {
        Scope scope=scope(principal,clientId,"READ",projectId);return registry.list(scope.clientId(),projectId,"EMPLOYEE",null,null,null,size,page).stream().map(this::response).toList();
    }
    @GetMapping("/{projectId}/employees/{employeeId}")
    public RecordResponse employee(@AuthenticationPrincipal Object principal,@PathVariable(required=false) UUID clientId,@PathVariable UUID projectId,@PathVariable UUID employeeId) {
        Scope scope=scope(principal,clientId,"READ",projectId);return response(registry.read(scope.clientId(),projectId,"EMPLOYEE",employeeId));
    }
    @PutMapping("/{projectId}/employees/{employeeId}/time-entries/{date}")
    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_TIME_UPDATED",operation="UPDATE",resourceType="PAYROLL_EMPLOYEE",resourceIndex=3)
    public RecordResponse time(@AuthenticationPrincipal Object principal,@PathVariable(required=false) UUID clientId,@PathVariable UUID projectId,@PathVariable UUID employeeId,@PathVariable LocalDate date,
            @RequestHeader("Idempotency-Key") String key,@RequestBody Edit<TimeEntry> request) {
        Scope scope=scope(principal,clientId,"MANAGE",projectId);return response(registry.time(scope.clientId(),projectId,employeeId,date,revision(request.expectedRevision()),required(request.details()),scope.actor(),key));
    }
    @GetMapping("/{projectId}/employees/{employeeId}/time-entries")
    public List<RecordResponse> time(@AuthenticationPrincipal Object principal,@PathVariable(required=false) UUID clientId,@PathVariable UUID projectId,@PathVariable UUID employeeId,
            @RequestParam LocalDate from,@RequestParam LocalDate to,@RequestParam(defaultValue="100") int size,@RequestParam(defaultValue="0") int page) {
        Scope scope=scope(principal,clientId,"READ",projectId);
        if(from.isAfter(to)) throw new PayrollProblem(400,"INVALID_DATE_RANGE");
        return registry.list(scope.clientId(),projectId,"TIME_ENTRY",employeeId,from.toString(),to.toString(),size,page).stream().map(this::response).toList();
    }
    @PutMapping("/{projectId}/employees/{employeeId}/reports/{period}")
    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_REPORT_UPDATED",operation="UPDATE",resourceType="PAYROLL_EMPLOYEE",resourceIndex=3)
    public RecordResponse report(@AuthenticationPrincipal Object principal,@PathVariable(required=false) UUID clientId,@PathVariable UUID projectId,@PathVariable UUID employeeId,@PathVariable YearMonth period,
            @RequestHeader("Idempotency-Key") String key,@RequestBody Edit<MonthlyReport> request) {
        Scope scope=scope(principal,clientId,"MANAGE",projectId);return response(registry.report(scope.clientId(),projectId,employeeId,period,revision(request.expectedRevision()),required(request.details()),scope.actor(),key));
    }
    @GetMapping("/{projectId}/employees/{employeeId}/reports")
    public List<RecordResponse> reports(@AuthenticationPrincipal Object principal,@PathVariable(required=false) UUID clientId,@PathVariable UUID projectId,@PathVariable UUID employeeId,
            @RequestParam(defaultValue="100") int size,@RequestParam(defaultValue="0") int page) {
        Scope scope=scope(principal,clientId,"READ",projectId);return registry.list(scope.clientId(),projectId,"MONTH_REPORT",employeeId,null,null,size,page).stream().map(this::response).toList();
    }
    @GetMapping("/{projectId}/employees/{employeeId}/reports/{period}")
    public RecordResponse report(@AuthenticationPrincipal Object principal,@PathVariable(required=false) UUID clientId,@PathVariable UUID projectId,@PathVariable UUID employeeId,@PathVariable YearMonth period) {
        Scope scope=scope(principal,clientId,"READ",projectId);return registry.list(scope.clientId(),projectId,"MONTH_REPORT",employeeId,period.toString(),period.toString(),1,0)
                .stream().findFirst().map(this::response).orElseThrow(()->new PayrollProblem(404,"MONTH_REPORT_NOT_FOUND"));
    }
    @PostMapping("/{projectId}/runs")
    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_RUN_CALCULATED",operation="CREATE",resourceType="PAYROLL_PROJECT",resourceIndex=2)
    public RecordResponse calculate(@AuthenticationPrincipal Object principal,@PathVariable(required=false) UUID clientId,@PathVariable UUID projectId,
            @RequestHeader("Idempotency-Key") String key,@RequestBody PayrollCommands.Calculate request) {
        Scope scope=scope(principal,clientId,"CALCULATE",projectId);return response(registry.calculate(scope.clientId(),projectId,request,scope.actor(),key));
    }
    @GetMapping("/{projectId}/runs")
    public List<RecordResponse> runs(@AuthenticationPrincipal Object principal,@PathVariable(required=false) UUID clientId,@PathVariable UUID projectId,
            @RequestParam(defaultValue="100") int size,@RequestParam(defaultValue="0") int page) {
        Scope scope=scope(principal,clientId,"READ",projectId);return registry.list(scope.clientId(),projectId,"RUN",null,null,null,size,page).stream().map(this::response).toList();
    }
    @GetMapping("/{projectId}/runs/{runId}")
    public RecordResponse run(@AuthenticationPrincipal Object principal,@PathVariable(required=false) UUID clientId,@PathVariable UUID projectId,@PathVariable UUID runId) {
        Scope scope=scope(principal,clientId,"READ",projectId);return response(registry.read(scope.clientId(),projectId,"RUN",runId));
    }
    @PostMapping("/{projectId}/runs/{runId}/finalize")
    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_RUN_FINALIZED",operation="SUBMIT",resourceType="PAYROLL_RUN",resourceIndex=3)
    public RecordResponse finalizeRun(@AuthenticationPrincipal Object principal,@PathVariable(required=false) UUID clientId,@PathVariable UUID projectId,@PathVariable UUID runId,
            @RequestHeader("Idempotency-Key") String key,@RequestBody Finalize request) {
        Scope scope=scope(principal,clientId,"CREATE_PAYMENTS",projectId);return response(registry.finalizeRun(scope.clientId(),projectId,runId,revision(request.expectedRevision()),scope.actor(),key));
    }
    @GetMapping("/{projectId}/runs/{runId}/payments")
    public List<PaymentResponse> payments(@AuthenticationPrincipal Object principal,@PathVariable(required=false) UUID clientId,@PathVariable UUID projectId,@PathVariable UUID runId) {
        Scope scope=scope(principal,clientId,"READ",projectId);return registry.payments(scope.clientId(),projectId,runId).stream().map(job->new PaymentResponse(
            job.id(),job.runId(),job.instruction().lineId(),job.instruction().kind().name(),job.instruction().amountMinor(),job.paymentId(),job.paymentRevision(),job.paymentState(),job.state(),job.attempts(),job.lastError(),job.nextAttemptAt())).toList();
    }
    private Scope scope(Object principal,UUID client,String action,UUID project) {
        if(principal instanceof PayrollIdentity identity) {
            if(client!=null) throw new PayrollProblem(403,"INVALID_CUSTOMER_ROUTE");
            access.require(identity,action,"PAYROLL_PROJECT",project==null?"*":project.toString());
            return new Scope(identity.clientId(),"user:"+identity.userId()+":"+identity.profileId());
        }
        if(principal instanceof WorkloadIdentity workload && client!=null) return new Scope(client,workload.workload());
        throw new PayrollProblem(401,"AUTHENTICATION_REQUIRED");
    }
    private RecordResponse response(RecordSnapshot record) {
        Class<?> type=switch(record.kind()) { case "PROJECT"->ProjectDetails.class;case "EMPLOYEE"->EmployeeDetails.class;case "TIME_ENTRY"->TimeEntry.class;case "MONTH_REPORT"->MonthlyReport.class;case "RUN"->PayrollRun.class;default->throw new IllegalStateException("Unknown payroll record"); };
        return new RecordResponse(record.id(),record.projectId(),record.employeeId(),record.kind(),record.revision(),json.read(record.data(),type),record.createdAt(),record.updatedAt());
    }
    private static long revision(Long revision) { if(revision==null) throw new PayrollProblem(400,"EXPECTED_REVISION_REQUIRED");return revision; }
    private static <T> T required(T details) { if(details==null) throw new PayrollProblem(400,"DETAILS_REQUIRED");return details; }
}
