package ua.obs.payroll.application.payment;

import java.util.UUID;

/** Payroll can create a draft and observe its state; it has no capability to sign or submit. */
public interface PaymentGateway {
    PaymentDraftReceipt create(PaymentDraftInstruction instruction);
    PaymentDraftReceipt read(UUID clientId, UUID paymentId);
}
