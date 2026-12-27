package ua.obs.payroll.audit;

import java.util.UUID;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.*;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** Runs outside transaction advice; failures remain durable after business rollback. */
@Aspect
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 100)
public class AuditAttemptAspect {
    private final ServiceAudit audit;
    public AuditAttemptAspect(ServiceAudit audit) { this.audit=audit; }
    @Around("@annotation(spec)")
    public Object attempt(ProceedingJoinPoint invocation, AuditAttempt spec) throws Throwable {
        if (audit.active()) {
            if (spec.employeeIndex()>=0 && spec.employeeIndex()<invocation.getArgs().length && invocation.getArgs()[spec.employeeIndex()] instanceof UUID employee)
                audit.enrich(AuditContext.employee(employee,null));
            for(Object arg:invocation.getArgs()) { var verified=audit.identity(arg); if (verified!=null) { audit.enrich(verified);break; } }
            if (audit.context().clientId()==null && spec.clientIndex()>=0 && spec.clientIndex()<invocation.getArgs().length && invocation.getArgs()[spec.clientIndex()] instanceof UUID client)
                audit.enrich(audit.context().withClient(client));
            Object result=invocation.proceed();audit.completedCall();return result;
        }
        Object[] args=invocation.getArgs(); AuditContext context=null;
        for (Object arg:args) { context=audit.identity(arg); if (context != null) break; }
        if (context == null && spec.employeeIndex()>=0 && spec.employeeIndex()<args.length && args[spec.employeeIndex()] instanceof UUID employee)
            context=AuditContext.employee(employee,null);
        if (context == null) context=spec.job().isEmpty() ? audit.context() : AuditContext.system(spec.job());
        if (context.actorType()==ua.obs.audit.api.v1.AuditActorType.AUDIT_ACTOR_TYPE_ANONYMOUS && spec.callerIndex()>=0 && spec.callerIndex()<args.length && args[spec.callerIndex()] instanceof String caller)
            context=AuditContext.trustedCaller(caller);
        if (context.clientId()==null && spec.clientIndex()>=0 && spec.clientIndex()<args.length && args[spec.clientIndex()] instanceof UUID client) context=context.withClient(client);
        audit.enter(context);
        try { Object result=invocation.proceed();audit.completedCall();return result; }
        catch (Throwable error) {
            if (!(error instanceof org.springframework.transaction.TransactionSystemException)
                    && !(error instanceof org.springframework.transaction.HeuristicCompletionException)) audit.failure(context,spec,args,error);
            else ServiceAudit.markFailure();
            throw error;
        }
        finally { audit.exit(); }
    }
}
