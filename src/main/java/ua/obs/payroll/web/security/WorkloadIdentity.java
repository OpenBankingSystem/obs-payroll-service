package ua.obs.payroll.web.security;

/** Principal authenticated by the TLS client certificate, never an HTTP identity header. */
public record WorkloadIdentity(String workload) {
}
