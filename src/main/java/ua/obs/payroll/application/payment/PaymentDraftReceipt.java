package ua.obs.payroll.application.payment;

import java.util.UUID;

/** External payment state and revision belong to Payment service, never to a local payroll state machine. */
public record PaymentDraftReceipt(UUID paymentId, long revision, String state) { }
