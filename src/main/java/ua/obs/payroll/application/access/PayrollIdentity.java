package ua.obs.payroll.application.access;

import java.util.Objects;
import java.util.UUID;

/** Corporate identity resolved by Auth, never from request parameters or headers. */
public record PayrollIdentity(UUID userId, UUID sessionId, UUID profileId, UUID clientId) {
    public PayrollIdentity {
        Objects.requireNonNull(userId);
        Objects.requireNonNull(sessionId);
        Objects.requireNonNull(profileId);
        Objects.requireNonNull(clientId);
    }
}
