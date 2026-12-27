package ua.obs.payroll.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.payroll.application.port.*;
import ua.obs.payroll.application.payment.*;
import ua.obs.payroll.application.documents.PayrollDocumentService;
import ua.obs.payroll.domain.*;
import ua.obs.payroll.domain.compensation.WorkSummary;
import ua.obs.payroll.domain.documents.*;
import ua.obs.payroll.domain.tax.*;

@Service @Transactional
public class PayrollRegistry implements ProjectScope,DocumentReferenceScope {
    private ua.obs.payroll.audit.ServiceAudit auditEvents;
    @org.springframework.beans.factory.annotation.Autowired public void auditEvents(ua.obs.payroll.audit.ServiceAudit auditEvents) { this.auditEvents=auditEvents; }
    private final PayrollStore store;
    private final PayrollJson json;
    private final PaymentJobStore payments;
    private final Clock clock;
    private final PayrollCalculator calculator=new PayrollCalculator();
    public PayrollRegistry(PayrollStore store,PayrollJson json,PaymentJobStore payments,Clock clock) {
        this.store=store;this.json=json;this.payments=payments;this.clock=clock;
    }
    // Lazy resolution avoids the document service -> ownership scope dependency cycle.
    @org.springframework.beans.factory.annotation.Autowired
    void documentService(@org.springframework.context.annotation.Lazy PayrollDocumentService documents) { this.documents=documents; }
    private PayrollDocumentService documents;

    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_PROJECT_CREATED", operation="CREATE", resourceType="PAYROLL_RECORD", clientIndex=0, callerIndex=2)
    public RecordSnapshot createProject(UUID client,ProjectDetails details,String actor,String key) {
        return write(client,actor,key,"CREATE_PROJECT:"+json.write(details),()-> {
            UUID id=PayrollRules.nextId(clock.instant());
            return save(client,id,null,"PROJECT",null,null,details.legalTaxId(),null,details,actor);
        });
    }
    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_PROJECT_UPDATED", operation="UPDATE", resourceType="PAYROLL_RECORD", clientIndex=0, callerIndex=4)
    public RecordSnapshot updateProject(UUID client,UUID project,long revision,ProjectDetails details,String actor,String key) {
        return write(client,actor,key,"UPDATE_PROJECT:"+project+":"+revision+":"+json.write(details),()-> {
            RecordSnapshot old=locked(client,project,"PROJECT",project); PayrollRules.revision(old.revision(),revision);
            return save(client,project,null,"PROJECT",null,null,details.legalTaxId(),old,details,actor);
        });
    }
    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_EMPLOYEE_CREATED", operation="CREATE", resourceType="PAYROLL_RECORD", clientIndex=0, callerIndex=3)
    public RecordSnapshot createEmployee(UUID client,UUID project,EmployeeDetails details,String actor,String key) {
        return write(client,actor,key,"CREATE_EMPLOYEE:"+project+":"+json.write(details),()-> {
            locked(client,project,"PROJECT",project);
            UUID id=PayrollRules.nextId(clock.instant());
            return save(client,project,id,"EMPLOYEE",null,details.externalReference(),details.taxId(),null,details,actor);
        });
    }
    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_EMPLOYEE_UPDATED", operation="UPDATE", resourceType="PAYROLL_RECORD", clientIndex=0, callerIndex=5)
    public RecordSnapshot updateEmployee(UUID client,UUID project,UUID employee,long revision,EmployeeDetails details,String actor,String key) {
        return write(client,actor,key,"UPDATE_EMPLOYEE:"+project+":"+employee+":"+revision+":"+json.write(details),()-> {
            locked(client,project,"PROJECT",project);
            RecordSnapshot old=require(client,project,"EMPLOYEE",employee); PayrollRules.revision(old.revision(),revision);
            EmployeeDetails previous=json.read(old.data(),EmployeeDetails.class);
            if (!previous.taxId().equals(details.taxId()) || !previous.externalReference().equals(details.externalReference()))
                throw new PayrollProblem(409,"EMPLOYEE_IDENTITY_IMMUTABLE");
            return save(client,project,employee,"EMPLOYEE",null,details.externalReference(),details.taxId(),old,details,actor);
        });
    }
    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_COMPENSATION_CHANGED", operation="UPDATE", resourceType="PAYROLL_RECORD", clientIndex=0, callerIndex=5)
    public RecordSnapshot compensation(UUID client,UUID project,UUID employee,long revision,
            ua.obs.payroll.domain.compensation.Compensation compensation,String actor,String key) {
        return write(client,actor,key,"COMPENSATION:"+project+":"+employee+":"+revision+":"+json.write(compensation),()-> {
            locked(client,project,"PROJECT",project);
            RecordSnapshot old=require(client,project,"EMPLOYEE",employee); PayrollRules.revision(old.revision(),revision);
            EmployeeDetails person=json.read(old.data(),EmployeeDetails.class).withCompensation(compensation);
            return save(client,project,employee,"EMPLOYEE",null,person.externalReference(),person.taxId(),old,person,actor);
        });
    }
    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_REPORTS_UPDATED", operation="UPDATE", resourceType="PAYROLL_RECORD", clientIndex=0, callerIndex=3)
    public PayrollCommands.ReportResults reports(UUID client,UUID project,PayrollCommands.Reports request,String actor,String key) {
        String fingerprint=hash("REPORT_BATCH:"+project+":"+json.write(request));
        String replay=store.replay(client,actor,key,fingerprint);
        if(replay!=null) return json.read(replay,PayrollCommands.ReportResults.class);
        List<RecordSnapshot> result=new ArrayList<>();
        for(PayrollCommands.ReportItem item:request.reports()) {
            String itemKey=hash("REPORT_BATCH_ITEM:"+key+":"+item.employeeId());
            result.add(report(client,project,item.employeeId(),item.details().period(),item.expectedRevision(),item.details(),actor,itemKey));
        }
        PayrollCommands.ReportResults response=new PayrollCommands.ReportResults(List.copyOf(result));
        store.receipt(client,actor,key,fingerprint,json.write(response));return response;
    }
    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_TIME_UPDATED", operation="UPDATE", resourceType="PAYROLL_RECORD", clientIndex=0, callerIndex=6)
    public RecordSnapshot time(UUID client,UUID project,UUID employee,LocalDate date,long revision,TimeEntry entry,String actor,String key) {
        return write(client,actor,key,"TIME:"+project+":"+employee+":"+date+":"+revision+":"+json.write(entry),()-> {
            locked(client,project,"PROJECT",project);
            EmployeeDetails person=employee(client,project,employee);
            if (!date.equals(entry.date())) throw new PayrollProblem(400,"TIME_DATE_MISMATCH");
            employment(person,YearMonth.from(date));
            if (date.isBefore(person.hiredDate()) || person.terminatedDate()!=null && date.isAfter(person.terminatedDate()))
                throw new PayrollProblem(422,"TIME_OUTSIDE_EMPLOYMENT");
            unsettled(client,employee,YearMonth.from(date));
            RecordSnapshot old=store.locate(client,project,"TIME_ENTRY",employee,date.toString()).orElse(null);
            PayrollRules.revision(old==null?0:old.revision(),revision);
            return save(client,project,employee,"TIME_ENTRY",date.toString(),entry.externalReference(),null,old,entry,actor);
        });
    }
    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_REPORT_UPDATED", operation="UPDATE", resourceType="PAYROLL_RECORD", clientIndex=0, callerIndex=6)
    public RecordSnapshot report(UUID client,UUID project,UUID employee,YearMonth period,long revision,MonthlyReport report,String actor,String key) {
        return write(client,actor,key,"REPORT:"+project+":"+employee+":"+period+":"+revision+":"+json.write(report),()-> {
            locked(client,project,"PROJECT",project);
            EmployeeDetails person=employee(client,project,employee); employment(person,period); unsettled(client,employee,period);
            if (!period.equals(report.period())) throw new PayrollProblem(400,"REPORT_PERIOD_MISMATCH");
            reconcile(client,project,employee,report);
            evidence(client,project,employee,report);
            calculator.calculate(period,report.appliedCompensation(),report.work(),taxProfile(person,report),store.policy(period));
            RecordSnapshot old=store.locate(client,project,"MONTH_REPORT",employee,period.toString()).orElse(null);
            PayrollRules.revision(old==null?0:old.revision(),revision);
            return save(client,project,employee,"MONTH_REPORT",period.toString(),report.externalReference(),null,old,report,actor);
        });
    }
    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_RUN_CALCULATED", operation="CREATE", resourceType="PAYROLL_RECORD", clientIndex=0, callerIndex=3)
    public RecordSnapshot calculate(UUID client,UUID project,PayrollCommands.Calculate request,String actor,String key) {
        return write(client,actor,key,"CALCULATE:"+project+":"+json.write(request),()-> {
            RecordSnapshot projectRecord=locked(client,project,"PROJECT",project);
            if (request.period()==null || request.paymentDate()==null) throw new PayrollProblem(400,"PAYROLL_PERIOD_REQUIRED");
            PayrollRules.text(request.documentNumber(),64);
            ProjectDetails details=json.read(projectRecord.data(),ProjectDetails.class);
            if (request.paymentDate().isBefore(request.period().atDay(1)) || request.paymentDate().isBefore(details.contractDate()))
                throw new PayrollProblem(422,"INVALID_PAYMENT_DATE");
            List<RecordSnapshot> persons;
            if (request.employeeIds().isEmpty()) {
                persons=store.list(client,project,"EMPLOYEE",null,null,null,500,0).stream()
                        .filter(record->eligible(json.read(record.data(),EmployeeDetails.class),request.period())).toList();
                if (!store.list(client,project,"EMPLOYEE",null,null,null,1,500).isEmpty()) throw new PayrollProblem(422,"SELECT_EMPLOYEES_EXPLICITLY");
            } else {
                if (request.employeeIds().size()>500 || request.employeeIds().stream().distinct().count()!=request.employeeIds().size())
                    throw new PayrollProblem(400,"INVALID_EMPLOYEE_SELECTION");
                persons=request.employeeIds().stream().map(id->require(client,project,"EMPLOYEE",id)).toList();
            }
            if (persons.isEmpty()) throw new PayrollProblem(422,"PAYROLL_EMPLOYEES_REQUIRED");
            TaxPolicy policy=store.policy(request.period());
            List<PayrollLine> lines=new ArrayList<>();
            for (RecordSnapshot personRecord:persons) {
                EmployeeDetails person=json.read(personRecord.data(),EmployeeDetails.class);
                if (!eligible(person,request.period())) throw new PayrollProblem(422,"EMPLOYEE_INACTIVE_OR_OUTSIDE_PERIOD");
                employment(person,request.period()); unsettled(client,personRecord.id(),request.period());
                RecordSnapshot reportRecord=store.locate(client,project,"MONTH_REPORT",personRecord.id(),request.period().toString())
                        .orElseThrow(()->new PayrollProblem(422,"MONTHLY_REPORT_REQUIRED"));
                MonthlyReport report=json.read(reportRecord.data(),MonthlyReport.class);
                reconcile(client,project,personRecord.id(),report); evidence(client,project,personRecord.id(),report);
                PayrollCalculation calculation=calculator.calculate(request.period(),report.appliedCompensation(),report.work(),taxProfile(person,report),policy);
                AlreadyPaidTaxes paid=report.alreadyPaidTaxes();
                lines.add(new PayrollLine(PayrollRules.nextId(clock.instant()),personRecord.id(),personRecord.revision(),reportRecord.revision(),person,report,calculation,
                        remainder(calculation.incomeTaxMinor(),paid.incomeTaxMinor()),remainder(calculation.militaryLevyMinor(),paid.militaryLevyMinor()),
                        remainder(calculation.employerContributionMinor(),paid.contributionMinor())));
            }
            PayrollRun run=new PayrollRun(request.period(),request.paymentDate(),request.documentNumber(),"CALCULATED",projectRecord.revision(),details,policy,lines,PayrollTotals.from(lines),null);
            return save(client,project,null,"RUN",request.period().toString(),request.documentNumber(),null,null,run,actor);
        });
    }
    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_RUN_FINALIZED", operation="SUBMIT", resourceType="PAYROLL_RECORD", clientIndex=0, callerIndex=4)
    public RecordSnapshot finalizeRun(UUID client,UUID project,UUID runId,long revision,String actor,String key) {
        return write(client,actor,key,"FINALIZE:"+project+":"+runId+":"+revision,()-> {
            RecordSnapshot projectRecord=locked(client,project,"PROJECT",project);
            RecordSnapshot record=require(client,project,"RUN",runId); PayrollRules.revision(record.revision(),revision);
            PayrollRun run=json.read(record.data(),PayrollRun.class);
            if (!run.state().equals("CALCULATED")) throw new PayrollProblem(409,"RUN_NOT_CALCULATED");
            PayrollRules.revision(projectRecord.revision(),run.projectRevision());
            store.lockScope(client,client,"settlements:"+run.period());
            for(PayrollLine line:run.lines()) {
                PayrollRules.revision(require(client,project,"EMPLOYEE",line.employeeId()).revision(),line.employeeRevision());
                RecordSnapshot currentReport=store.locate(client,project,"MONTH_REPORT",line.employeeId(),run.period().toString()).orElseThrow(()->new PayrollProblem(409,"REPORT_CHANGED"));
                PayrollRules.revision(currentReport.revision(),line.reportRevision());
                reconcile(client,project,line.employeeId(),line.report()); evidence(client,project,line.employeeId(),line.report());
                unsettled(client,line.employeeId(),run.period());
                store.settle(client,line.employeeId(),run.period(),runId);
            }
            PayrollDocumentMetadata register=documents.store(client,project,runId,DocumentType.PAYROLL_REGISTER,
                    "payroll-"+run.period()+"-"+runId+".csv","text/csv",register(run),actor);
            PayrollRun finalized=run.finalized(register.id());
            RecordSnapshot result=save(client,project,null,"RUN",run.period().toString(),run.documentNumber(),null,record,finalized,actor);
            for(PayrollLine line:run.lines()) if(line.calculation().payableNetMinor()>0)
                enqueue(client,project,runId,line.id(),PayrollPaymentKind.PAYROLL_SALARY,run,line.employee().fullName(),line.employee().taxId(),line.employee().recipientIban(),line.employee().bankName(),line.calculation().payableNetMinor(),null);
            tax(client,project,runId,run,PayrollPaymentKind.PAYROLL_PIT,run.project().incomeTaxRecipient(),run.totals().incomeTaxPayableMinor());
            tax(client,project,runId,run,PayrollPaymentKind.PAYROLL_MILITARY,run.project().militaryLevyRecipient(),run.totals().militaryLevyPayableMinor());
            tax(client,project,runId,run,PayrollPaymentKind.PAYROLL_ESV,run.project().contributionRecipient(),run.totals().contributionPayableMinor());
            return result;
        });
    }
    @Transactional(readOnly=true)
    public RecordSnapshot read(UUID client,UUID project,String kind,UUID id) { return require(client,project,kind,id); }
    @Transactional(readOnly=true)
    public List<RecordSnapshot> list(UUID client,UUID project,String kind,UUID employee,String from,String to,int size,int page) {
        if (project!=null) requireProject(client,project);
        if (employee!=null) require(client,project,"EMPLOYEE",employee);
        return store.list(client,project,kind,employee,from,to,size,page);
    }
    @Transactional(readOnly=true)
    public List<PaymentJob> payments(UUID client,UUID project,UUID run) { require(client,project,"RUN",run);return payments.list(client,project,run); }
    @Transactional(readOnly=true)
    public void requireProject(UUID client,UUID project) { require(client,project,"PROJECT",project); }
    @Transactional(readOnly=true)
    public void requireReferences(UUID client,UUID project,UUID run,UUID employee) {
        requireProject(client,project); if(run!=null) require(client,project,"RUN",run); if(employee!=null) require(client,project,"EMPLOYEE",employee);
    }
    private RecordSnapshot require(UUID client,UUID project,String kind,UUID id) {
        return store.find(client,project,kind,id).orElseThrow(()->new PayrollProblem(404,kind+"_NOT_FOUND"));
    }
    private RecordSnapshot locked(UUID client,UUID project,String kind,UUID id) {
        return store.lock(client,project,kind,id).orElseThrow(()->new PayrollProblem(404,kind+"_NOT_FOUND"));
    }
    private EmployeeDetails employee(UUID client,UUID project,UUID employee) { return json.read(require(client,project,"EMPLOYEE",employee).data(),EmployeeDetails.class); }
    private RecordSnapshot save(UUID client,UUID project,UUID employee,String kind,String period,String external,String taxId,
            RecordSnapshot old,Object data,String actor) {
        UUID id=old==null ? kind.equals("PROJECT")?project:kind.equals("EMPLOYEE")?employee:PayrollRules.nextId(clock.instant()) : old.id();
        RecordSnapshot record=new RecordSnapshot(id,client,project,employee,kind,period,external,taxId,old==null?1:old.revision()+1,json.write(data),old==null?clock.instant():old.createdAt(),clock.instant());
        store.save(record);store.audit(client,project,id,actor,kind+"_SAVED");
        auditEvents.success(auditEvents.caller(actor,client),kind.equals("RUN")?(old==null?"PAYROLL_RUN_CALCULATED":"PAYROLL_RUN_FINALIZED"):"PAYROLL_"+kind+(old==null?"_CREATED":"_UPDATED"),kind.equals("RUN")&&old!=null?"SUBMIT":old==null?"CREATE":"UPDATE","PAYROLL_"+kind,id,record.revision());
        return record;
    }
    private RecordSnapshot write(UUID client,String actor,String key,String request,Supplier<RecordSnapshot> command) {
        String fingerprint=hash(request);
        String replay=store.replay(client,actor,key,fingerprint);
        if(replay!=null) return json.read(replay,RecordSnapshot.class);
        RecordSnapshot result=command.get();store.receipt(client,actor,key,fingerprint,json.write(result));return result;
    }
    private static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch(java.security.NoSuchAlgorithmException exception) { throw new IllegalStateException(exception); }
    }
    private void reconcile(UUID client,UUID project,UUID employee,MonthlyReport report) {
        List<RecordSnapshot> entries=store.list(client,project,"TIME_ENTRY",employee,report.period().atDay(1).toString(),report.period().atEndOfMonth().toString(),32,0);
        if(entries.isEmpty() && report.basis().equals("DAILY")) throw new PayrollProblem(422,"DAILY_TIME_REQUIRED");
        if(!entries.isEmpty()) {
            long worked=0;long planned=0;
            for(RecordSnapshot record:entries) { TimeEntry entry=json.read(record.data(),TimeEntry.class);worked+=entry.workedMinutes();planned+=entry.plannedMinutes(); }
            if(worked!=report.work().workedMinutes() || planned!=report.work().plannedMinutes()) throw new PayrollProblem(422,"TIME_REPORT_MISMATCH");
        }
    }
    private void evidence(UUID client,UUID project,UUID employee,MonthlyReport report) {
        for(UUID id:report.supportingDocuments()) {
            PayrollDocumentMetadata document=documents.read(client,project,id);
            if(document.state()==DocumentState.REVOKED || document.employeeId()!=null && !document.employeeId().equals(employee)
                    || document.type()!=DocumentType.TAX_EVIDENCE && document.type()!=DocumentType.BANK_RESPONSE)
                throw new PayrollProblem(422,"INVALID_TAX_EVIDENCE");
        }
    }
    private static EmployeeTaxProfile taxProfile(EmployeeDetails person,MonthlyReport report) {
        return report.appliedTaxProfile()==null?person.taxProfile():report.appliedTaxProfile();
    }
    private static boolean eligible(EmployeeDetails person,YearMonth period) {
        return (person.active() || person.terminatedDate()!=null) && !person.hiredDate().isAfter(period.atEndOfMonth())
                && (person.terminatedDate()==null || !person.terminatedDate().isBefore(period.atDay(1)));
    }
    private static void employment(EmployeeDetails employee,YearMonth period) {
        if (employee.hiredDate().isAfter(period.atEndOfMonth()) || employee.terminatedDate()!=null && employee.terminatedDate().isBefore(period.atDay(1)))
            throw new PayrollProblem(422,"PERIOD_OUTSIDE_EMPLOYMENT");
    }
    private void unsettled(UUID client,UUID employee,YearMonth period) { if(store.settled(client,employee,period)) throw new PayrollProblem(409,"PERIOD_ALREADY_SETTLED"); }
    private static long remainder(long total,long paid) { if(paid>total) throw new PayrollProblem(422,"PAID_TAX_EXCEEDS_ACCRUAL");return total-paid; }
    private void tax(UUID client,UUID project,UUID runId,PayrollRun run,PayrollPaymentKind kind,Payee recipient,long amount) {
        if(amount>0) enqueue(client,project,runId,null,kind,run,recipient.name(),recipient.taxId(),recipient.iban(),recipient.bankName(),amount,recipient.budgetCode());
    }
    private void enqueue(UUID client,UUID project,UUID runId,UUID line,PayrollPaymentKind kind,PayrollRun run,String name,String taxId,String iban,String bank,long amount,String budget) {
        UUID key=PayrollRules.nextId(clock.instant());
        String purpose=kind==PayrollPaymentKind.PAYROLL_SALARY ? "Заробітна плата за "+run.period()+", відомість "+run.documentNumber() : "101; "+taxDescription(kind)+" за "+run.period()+", "+run.project().legalTaxId()+", відомість "+run.documentNumber();
        payments.enqueue(new PaymentDraftInstruction(key,client,project,runId,line==null?key:line,kind,run.project().sourceAccountId(),name,taxId,iban,bank,amount,run.paymentDate(),purpose,budget));
    }
    private static String taxDescription(PayrollPaymentKind kind) {
        return switch(kind) {
            case PAYROLL_PIT -> "Податок на доходи фізичних осіб із заробітної плати";
            case PAYROLL_MILITARY -> "Військовий збір із заробітної плати";
            case PAYROLL_ESV -> "Єдиний внесок на загальнообов'язкове державне соціальне страхування";
            default -> throw new IllegalArgumentException("Expected tax payment");
        };
    }
    private static byte[] register(PayrollRun run) {
        StringBuilder csv=new StringBuilder("period;document_number;employee_number;full_name;tax_id;iban;payable_net_uah\r\n");
        for(PayrollLine line:run.lines()) csv.append(cell(run.period().toString())).append(';').append(cell(run.documentNumber())).append(';')
                .append(cell(line.employee().employeeNumber())).append(';').append(cell(line.employee().fullName())).append(';').append(cell(line.employee().taxId())).append(';')
                .append(cell(line.employee().recipientIban())).append(';').append(java.math.BigDecimal.valueOf(line.calculation().payableNetMinor(),2).toPlainString()).append("\r\n");
        return csv.toString().getBytes(StandardCharsets.UTF_8);
    }
    private static String cell(String value) {
        if(value.stripLeading().matches("^[=+@-].*")) value="'"+value;
        return "\""+value.replace("\"","\"\"")+"\"";
    }
}
