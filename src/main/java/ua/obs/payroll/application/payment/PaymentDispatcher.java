package ua.obs.payroll.application.payment;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ua.obs.payroll.domain.PayrollProblem;

@Component
@ConditionalOnProperty(prefix="payroll.worker",name="enabled",havingValue="true",matchIfMissing=true)
public class PaymentDispatcher {
    private static final Set<String> TERMINAL=Set.of("EXECUTED","REJECTED","CANCELLED");
    private final PaymentJobStore jobs;
    private final PaymentGateway gateway;
    private final Clock clock;
    public PaymentDispatcher(PaymentJobStore jobs,PaymentGateway gateway,Clock clock) { this.jobs=jobs;this.gateway=gateway;this.clock=clock; }
    @Scheduled(fixedDelayString="${payroll.worker.delay-ms:1000}")
    public void dispatch() { for(int index=0;index<20 && dispatchOne();index++) { } }
    public boolean dispatchOne() {
        Optional<PaymentJob> claimed=jobs.claim(clock.instant());
        if (claimed.isEmpty()) return false;
        PaymentJob job=claimed.get();
        try {
            PaymentDraftReceipt result=job.paymentId()==null ? gateway.create(job.instruction()) : gateway.read(job.clientId(),job.paymentId());
            jobs.complete(job,result,clock.instant().plusSeconds(30),TERMINAL.contains(result.state()));
        } catch (RuntimeException exception) {
            String code=exception instanceof PayrollProblem problem ? problem.code() : "PAYMENT_DEPENDENCY_UNAVAILABLE";
            jobs.fail(job,code,clock.instant().plusSeconds(Math.min(300,1L<<Math.min(8,job.attempts()))));
        }
        return true;
    }
}
