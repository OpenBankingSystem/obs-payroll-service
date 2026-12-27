package ua.obs.payroll.audit;

import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.security.core.context.SecurityContextHolder;
import ua.obs.payroll.application.access.PayrollIdentity;

/** Carries verified identity through nested local transactions without copying request bodies or tokens. */
@Component
public class ServiceAudit {
    private final AuditTrail trail;
    private final ThreadLocal<AuditContext> attempt = new ThreadLocal<>();
    private final ThreadLocal<java.util.concurrent.atomic.AtomicBoolean> committed = new ThreadLocal<>();
    public ServiceAudit(AuditTrail trail) { this.trail = trail; }
    public boolean active() { return attempt.get() != null; }
    public void enter(AuditContext context) { attempt.set(context); committed.set(new java.util.concurrent.atomic.AtomicBoolean()); remember(context); }
    public void enrich(AuditContext context) { attempt.set(context); remember(context); }
    private static void remember(AuditContext context) {
        if (org.springframework.web.context.request.RequestContextHolder.getRequestAttributes() instanceof org.springframework.web.context.request.ServletRequestAttributes attributes)
            attributes.getRequest().setAttribute(AuditHttpFailureFilter.CONTEXT,context);
    }
    public static void markFailure() {
        if (org.springframework.web.context.request.RequestContextHolder.getRequestAttributes() instanceof org.springframework.web.context.request.ServletRequestAttributes attributes)
            attributes.getRequest().setAttribute(AuditHttpFailureFilter.RECORDED,true);
    }
    public void exit() { attempt.remove(); committed.remove(); }
    public AuditContext identity(Object value) {
        if (value instanceof PayrollIdentity actor && actor.userId()!=null && actor.clientId()!=null) return AuditContext.customer(actor.userId(), actor.profileId(), actor.clientId(), actor.sessionId(), channel());
        if (value instanceof ua.obs.payroll.web.security.WorkloadIdentity actor) return AuditContext.workload(actor.workload());
        return null;
    }
    private static String channel() {
        if (org.springframework.web.context.request.RequestContextHolder.getRequestAttributes() instanceof org.springframework.web.context.request.ServletRequestAttributes attributes)
            return attributes.getRequest().getRequestURI().startsWith("/api/mobile/") ? "MOBILE" : "WEB";
        return "API";
    }
    public AuditContext context() {
        if (attempt.get() != null) return attempt.get();
        var auth = SecurityContextHolder.getContext().getAuthentication();
        AuditContext principal = auth == null ? null : identity(auth.getPrincipal());
        if (principal != null) return principal;
        String workload = null;
        return workload == null ? AuditContext.anonymous(channel()) : AuditContext.workload(workload);
    }
    public AuditContext caller(String caller, UUID client) {
        AuditContext current = context();
        if (current.actorType() != ua.obs.audit.api.v1.AuditActorType.AUDIT_ACTOR_TYPE_ANONYMOUS) return current.withClient(client);
        if ("payroll-payment-dispatcher".equals(caller)) return AuditContext.system(caller).withClient(client);
        return AuditContext.trustedCaller(caller).withClient(client);
    }
    public void success(String action, String operation, String type, Object id, Long revision, UUID client) {
        trail.success(context().withClient(client), action, operation, type, String.valueOf(id), revision);
        markBusinessCommit();
    }
    public void success(AuditContext context, String action, String operation, String type, Object id, Long revision) {
        trail.success(context, action, operation, type, String.valueOf(id), revision);
        markBusinessCommit();
    }
    public void outcome(AuditContext context, String action, String operation, String type, Object id, Long revision, String outcome, String reason) {
        trail.outcome(context, action, operation, type, String.valueOf(id), revision, outcome, reason==null?null:safeReason(reason));
        markBusinessCommit();
    }
    public boolean businessCommitted() { return committed.get()!=null && committed.get().get(); }
    /** Called after transaction advice returns, including an idempotent replay with a stored result. */
    public void completedCall() {
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) { markBusinessCommit(); return; }
        var marker=committed.get();if(marker!=null) marker.set(true);
        if (org.springframework.web.context.request.RequestContextHolder.getRequestAttributes() instanceof org.springframework.web.context.request.ServletRequestAttributes attributes)
            attributes.getRequest().setAttribute(AuditHttpFailureFilter.BUSINESS_COMMITTED,true);
    }
    private void markBusinessCommit() {
        var marker=committed.get();
        jakarta.servlet.http.HttpServletRequest request=org.springframework.web.context.request.RequestContextHolder.getRequestAttributes() instanceof org.springframework.web.context.request.ServletRequestAttributes attributes ? attributes.getRequest() : null;
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive())
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization() {
                @Override public void afterCompletion(int status) {
                    if (status==STATUS_COMMITTED) {
                        if(marker!=null) marker.set(true);
                        if(request!=null) request.setAttribute(AuditHttpFailureFilter.BUSINESS_COMMITTED,true);
                    }
                }
            });
    }
    private boolean responseFailureAfterCommit(String action) {
        if (!businessCommitted()) return false;
        markFailure();
        org.slf4j.LoggerFactory.getLogger(ServiceAudit.class).warn("Response failed after committed audited action {}",action);
        return true;
    }
    private static String safeReason(String code) { return code.matches("[A-Z][A-Z0-9_]{1,63}")?code:"OPERATION_FAILED"; }
    public void transportFailure(String action,String operation,Throwable error) {
        if(responseFailureAfterCommit(action)) return;
        if (error instanceof org.springframework.transaction.TransactionSystemException || error instanceof org.springframework.transaction.HeuristicCompletionException) { markFailure(); return; }
        String reason="INVALID_REQUEST"; boolean denied=false;
        if (error instanceof ua.obs.payroll.domain.PayrollProblem domain) { reason=domain.code();denied=domain.httpStatus()==401||domain.httpStatus()==403; }
        else if (error instanceof org.springframework.dao.DataAccessException) reason="PERSISTENCE_FAILURE";
        try { trail.failure(context(),action,operation,null,null,safeReason(reason),denied);markFailure(); }
        catch(RuntimeException unavailable) { error.addSuppressed(unavailable);markFailure(); }
    }
    public void denied(AuditContext context,String action,String operation,String reason) {
        try { trail.failure(context,action,operation,null,null,reason,true); }
        catch(RuntimeException unavailable) { org.slf4j.LoggerFactory.getLogger(ServiceAudit.class).warn("Audit denial unavailable for action {}",action); }
    }
    public void failure(AuditContext context, AuditAttempt spec, Object[] args, Throwable error) {
        if(responseFailureAfterCommit(spec.action())) return;
        String reason="INTERNAL_ERROR"; boolean denied=false;
        if (error instanceof ua.obs.payroll.domain.PayrollProblem domain) { reason=domain.code(); denied=domain.httpStatus()==401 || domain.httpStatus()==403; }
        else if (error instanceof org.springframework.dao.DataAccessException) reason="PERSISTENCE_FAILURE";
        String id=null;
        if (spec.resourceIndex() >= 0 && spec.resourceIndex() < args.length) {
            Object resource=args[spec.resourceIndex()];
            if(resource instanceof UUID uuid) id=uuid.toString();
            else if(resource instanceof String value) {
                try { var uuid=UUID.fromString(value); if(uuid.toString().equals(value) && uuid.variant()==2) id=value; }
                catch(IllegalArgumentException invalidIdentifier) { /* Unverified text never enters audit. */ }
            }
        }
        try { trail.failure(context, spec.action(), spec.operation(), id == null ? null : spec.resourceType(), id, safeReason(reason), denied); markFailure(); }
        catch (RuntimeException recordingFailure) { error.addSuppressed(recordingFailure); markFailure(); }
    }
}
