package ua.obs.payroll.application.payment;
import java.time.Instant;
import java.util.UUID;
public record PaymentJob(UUID id,UUID clientId,UUID projectId,UUID runId,PaymentDraftInstruction instruction,
        UUID paymentId,Long paymentRevision,String paymentState,String state,int attempts,Instant nextAttemptAt,
        UUID leaseId,String lastError) { }
