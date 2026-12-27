package ua.obs.payroll.application.access;

public interface PayrollAccess {
    PayrollIdentity authenticate(String token);

    void require(PayrollIdentity identity, String action, String resourceType, String resourceId);

    boolean allowed(PayrollIdentity identity, String action, String resourceType, String resourceId);
}
