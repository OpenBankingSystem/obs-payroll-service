package ua.obs.payroll.application.payment;

import java.time.LocalDate;
import java.util.UUID;

/** Payment content is snapshotted into the payroll outbox before any remote call. Amounts are UAH kopiykas. */
public record PaymentDraftInstruction(UUID idempotencyKey, UUID clientId, UUID projectId, UUID runId, UUID lineId,
        PayrollPaymentKind kind, UUID sourceAccountId, String recipientName, String recipientTaxId,
        String recipientIban, String recipientBankName, long amountMinor, LocalDate documentDate, String purpose, String budgetCode) { }
