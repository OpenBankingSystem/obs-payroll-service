package ua.obs.payroll.infrastructure.payment;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("payroll.payment")
public record PaymentGatewayProperties(String address, String certificate, String privateKey, String ca, Long deadlineMs) {
    public PaymentGatewayProperties {
        deadlineMs = deadlineMs == null ? 5000L : deadlineMs;
        if (deadlineMs < 100 || deadlineMs > 30000) throw new IllegalArgumentException("Payment deadline must be between 100 and 30000 ms");
    }
}
