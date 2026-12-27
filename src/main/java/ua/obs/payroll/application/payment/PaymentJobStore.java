package ua.obs.payroll.application.payment;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
public interface PaymentJobStore {
    void enqueue(PaymentDraftInstruction instruction);
    Optional<PaymentJob> claim(Instant now);
    boolean complete(PaymentJob job,PaymentDraftReceipt receipt,Instant next,boolean terminal);
    void fail(PaymentJob job,String error,Instant next);
    List<PaymentJob> list(UUID clientId,UUID projectId,UUID runId);
}
