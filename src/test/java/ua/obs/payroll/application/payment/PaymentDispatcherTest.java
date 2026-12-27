package ua.obs.payroll.application.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ua.obs.payroll.domain.PayrollProblem;

class PaymentDispatcherTest {
    private static final Instant NOW = Instant.parse("2026-10-10T09:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final UUID CLIENT = UUID.fromString("01991df1-1000-7000-8000-000000000003");
    private static final UUID PAYMENT = UUID.fromString("01991df1-1000-7000-8000-000000000010");

    @Test
    void emptyQueueDoesNotContactPaymentService() {
        PaymentJobStore store = mock(PaymentJobStore.class);
        PaymentGateway gateway = mock(PaymentGateway.class);
        when(store.claim(NOW)).thenReturn(Optional.empty());
        assertThat(new PaymentDispatcher(store, gateway, CLOCK).dispatchOne()).isFalse();
        verifyNoInteractions(gateway);
    }

    @Test
    void ambiguousResponseRetriesThePersistedInstructionAndRecoversTheOriginalDraft() {
        PaymentJobStore store = mock(PaymentJobStore.class);
        PaymentDraftInstruction instruction = instruction();
        PaymentJob firstClaim = job(instruction, null, 1);
        PaymentJob retryClaim = job(instruction, null, 2);
        when(store.claim(NOW)).thenReturn(Optional.of(firstClaim), Optional.of(retryClaim));
        LostResponseGateway gateway = new LostResponseGateway();
        PaymentDispatcher dispatcher = new PaymentDispatcher(store, gateway, CLOCK);

        assertThat(dispatcher.dispatchOne()).isTrue();
        verify(store).fail(firstClaim, "PAYMENT_SERVICE_UNAVAILABLE", NOW.plusSeconds(2));
        assertThat(dispatcher.dispatchOne()).isTrue();

        assertThat(gateway.received).containsExactly(instruction, instruction);
        assertThat(gateway.drafts).hasSize(1).containsEntry(instruction.idempotencyKey(), PAYMENT);
        verify(store).complete(retryClaim, new PaymentDraftReceipt(PAYMENT, 1, "DRAFT"), NOW.plusSeconds(30), false);
        verify(store, times(1)).fail(any(), any(), any());
    }

    @Test
    void pollsAuthoritativePaymentRevisionAndStopsOnlyForFinalBankOutcomes() {
        for (String state : List.of("EXECUTED", "REJECTED", "CANCELLED", "FAILED", "AUTHORIZED", "DRAFT")) {
            PaymentJobStore store = mock(PaymentJobStore.class);
            PaymentGateway gateway = mock(PaymentGateway.class);
            PaymentJob claim = job(instruction(), PAYMENT, 2);
            PaymentDraftReceipt receipt = new PaymentDraftReceipt(PAYMENT, 8, state);
            when(store.claim(NOW)).thenReturn(Optional.of(claim));
            when(gateway.read(CLIENT, PAYMENT)).thenReturn(receipt);

            assertThat(new PaymentDispatcher(store, gateway, CLOCK).dispatchOne()).isTrue();

            verify(gateway).read(CLIENT, PAYMENT);
            verify(gateway, never()).create(any());
            verify(store).complete(claim, receipt, NOW.plusSeconds(30), List.of("EXECUTED", "REJECTED", "CANCELLED").contains(state));
            verify(store, never()).fail(any(), any(), any());
        }
    }

    @Test
    void doesNotWriteAnotherFailureWhenAnExpiredReclaimedLeaseRejectsCompletion() {
        PaymentJobStore store = mock(PaymentJobStore.class);
        PaymentGateway gateway = mock(PaymentGateway.class);
        PaymentJob staleClaim = job(instruction(), PAYMENT, 3);
        PaymentDraftReceipt receipt = new PaymentDraftReceipt(PAYMENT, 4, "EXECUTED");
        when(store.claim(NOW)).thenReturn(Optional.of(staleClaim));
        when(gateway.read(CLIENT, PAYMENT)).thenReturn(receipt);
        when(store.complete(staleClaim, receipt, NOW.plusSeconds(30), true)).thenReturn(false);

        assertThat(new PaymentDispatcher(store, gateway, CLOCK).dispatchOne()).isTrue();

        verify(store).complete(staleClaim, receipt, NOW.plusSeconds(30), true);
        verify(store, never()).fail(any(), any(), any());
        verify(gateway, never()).create(any());
    }

    @Test
    void capsRetryDelayForRepeatedDependencyFailuresAndRetainsSafeErrorCode() {
        PaymentJobStore store = mock(PaymentJobStore.class);
        PaymentGateway gateway = mock(PaymentGateway.class);
        PaymentJob claim = job(instruction(), null, 100);
        when(store.claim(NOW)).thenReturn(Optional.of(claim));
        when(gateway.create(claim.instruction())).thenThrow(new IllegalStateException("internal credentials and customer data"));

        assertThat(new PaymentDispatcher(store, gateway, CLOCK).dispatchOne()).isTrue();

        verify(store).fail(claim, "PAYMENT_DEPENDENCY_UNAVAILABLE", NOW.plusSeconds(256));
        verify(store, never()).complete(any(), any(), any(), eq(true));
        verify(store, never()).complete(any(), any(), any(), eq(false));
    }

    private static PaymentJob job(PaymentDraftInstruction instruction, UUID paymentId, int attempts) {
        return new PaymentJob(instruction.idempotencyKey(), CLIENT, instruction.projectId(), instruction.runId(), instruction,
                paymentId, paymentId == null ? null : 1L, paymentId == null ? null : "DRAFT", paymentId == null ? "PENDING" : "CREATED",
                attempts, NOW, UUID.randomUUID(), null);
    }

    private static PaymentDraftInstruction instruction() {
        return new PaymentDraftInstruction(UUID.randomUUID(), CLIENT, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                PayrollPaymentKind.PAYROLL_SALARY, UUID.randomUUID(), "Отримувач", "1234567890",
                "UA713223130000026000999010090", "Банк отримувача", 770000L, LocalDate.of(2026, 10, 10),
                "Зарплата за жовтень 2026", null);
    }

    /** Simulates a committed remote draft whose first success response was lost on the network. */
    private static final class LostResponseGateway implements PaymentGateway {
        private final List<PaymentDraftInstruction> received = new ArrayList<>();
        private final Map<UUID, UUID> drafts = new HashMap<>();
        @Override public PaymentDraftReceipt create(PaymentDraftInstruction instruction) {
            received.add(instruction);
            drafts.putIfAbsent(instruction.idempotencyKey(), PAYMENT);
            if (received.size() == 1) throw new PayrollProblem(503, "PAYMENT_SERVICE_UNAVAILABLE");
            return new PaymentDraftReceipt(drafts.get(instruction.idempotencyKey()), 1, "DRAFT");
        }
        @Override public PaymentDraftReceipt read(UUID clientId, UUID paymentId) { throw new AssertionError("Not a creation retry"); }
    }
}
