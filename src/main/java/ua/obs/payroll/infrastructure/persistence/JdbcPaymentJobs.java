package ua.obs.payroll.infrastructure.persistence;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.payroll.application.payment.*;
import ua.obs.payroll.application.port.PayrollJson;

@Repository
public class JdbcPaymentJobs implements PaymentJobStore {
    private ua.obs.payroll.audit.ServiceAudit auditEvents;
    @org.springframework.beans.factory.annotation.Autowired public void auditEvents(ua.obs.payroll.audit.ServiceAudit auditEvents) { this.auditEvents=auditEvents; }
    private final PaymentJobRows rows;
    private final PayrollJson json;
    JdbcPaymentJobs(PaymentJobRows rows,PayrollJson json) { this.rows=rows;this.json=json; }
    @Transactional
    public void enqueue(PaymentDraftInstruction instruction) {
        rows.enqueue(instruction.idempotencyKey(),instruction.clientId(),instruction.projectId(),instruction.runId(),json.write(instruction));
        auditEvents.success("PAYROLL_PAYMENT_QUEUED","CREATE","PAYROLL_PAYMENT_JOB",instruction.idempotencyKey(),null,instruction.clientId());
    }
    @Transactional
    public Optional<PaymentJob> claim(Instant now) {
        return rows.claim(UUID.randomUUID(),now.plusSeconds(180),now).map(this::job);
    }
    @Transactional
    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_PAYMENT_DISPATCHED",operation="SUBMIT",resourceType="PAYROLL_PAYMENT_JOB",job="payroll-payment-dispatcher")
    public boolean complete(PaymentJob job,PaymentDraftReceipt receipt,Instant next,boolean terminal) {
        boolean updated=rows.complete(receipt.paymentId(),receipt.revision(),receipt.state(),terminal?"COMPLETE":"CREATED",next,job.id(),job.leaseId())==1;
        if (updated) auditEvents.success(ua.obs.payroll.audit.AuditContext.system("payroll-payment-dispatcher").withClient(job.clientId()),terminal?"PAYROLL_PAYMENT_COMPLETED":"PAYROLL_PAYMENT_DRAFT_CREATED","UPDATE","PAYROLL_PAYMENT_JOB",job.id(),null);
        return updated;
    }
    @Transactional
    @ua.obs.payroll.audit.AuditAttempt(action="PAYROLL_PAYMENT_DISPATCHED",operation="SUBMIT",resourceType="PAYROLL_PAYMENT_JOB",job="payroll-payment-dispatcher")
    public void fail(PaymentJob job,String error,Instant next) {
        int updated=rows.fail(next,error,job.id(),job.leaseId());
        if (updated==1) auditEvents.outcome(ua.obs.payroll.audit.AuditContext.system("payroll-payment-dispatcher").withClient(job.clientId()),"PAYROLL_PAYMENT_FAILED","SUBMIT","PAYROLL_PAYMENT_JOB",job.id(),null,"FAILED",error);
    }
    public List<PaymentJob> list(UUID client,UUID project,UUID run) {
        return rows.list(client,project,run).stream().map(this::job).toList();
    }
    private PaymentJob job(PaymentJobRows.Row row) {
        return new PaymentJob(row.id(),row.clientId(),row.projectId(),row.runId(),json.read(row.instruction(),PaymentDraftInstruction.class),
                row.paymentId(),row.paymentRevision(),row.paymentState(),row.state(),row.attempts(),row.nextAttemptAt(),row.leaseId(),row.lastError());
    }
}
