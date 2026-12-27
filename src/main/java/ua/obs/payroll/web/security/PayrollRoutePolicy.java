package ua.obs.payroll.web.security;

import java.util.Set;

final class PayrollRoutePolicy {
    private static final Set<String> ALLOWED_METHODS = Set.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE");
    private PayrollRoutePolicy() { }
    enum Role { HEALTH, CUSTOMER, READER, WRITER, CRM, DENIED }

    static Role role(String method, String path) {
        boolean read = "GET".equals(method) || "HEAD".equals(method);
        if (read && (path.equals("/actuator/health") || path.equals("/actuator/health/liveness")
                || path.equals("/actuator/health/readiness"))) return Role.HEALTH;
        if (!ALLOWED_METHODS.contains(method)) return Role.DENIED;
        if (path.equals("/api/v1/payroll/projects") || path.startsWith("/api/v1/payroll/projects/")) {
            return Role.CUSTOMER;
        }
        if (path.matches("/crm/v1/clients/[^/]+/payroll/projects(?:/.*)?")) return Role.CRM;
        if (path.matches("/internal/v1/clients/[^/]+/payroll/projects(?:/.*)?")) {
            return read ? Role.READER : Role.WRITER;
        }
        return Role.DENIED;
    }
}
