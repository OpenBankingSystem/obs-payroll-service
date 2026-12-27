package ua.obs.payroll.infrastructure.payment;

import io.grpc.ManagedChannel;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.NettyChannelBuilder;
import io.netty.handler.ssl.SslContext;
import jakarta.annotation.PreDestroy;
import java.io.File;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;
import ua.obs.payroll.application.payment.PaymentDraftInstruction;
import ua.obs.payroll.application.payment.PaymentDraftReceipt;
import ua.obs.payroll.application.payment.PaymentGateway;
import ua.obs.payroll.application.payment.PayrollPaymentKind;
import ua.obs.payroll.domain.PayrollProblem;
import ua.obs.payroll.infrastructure.paymentwire.CreatePayrollDraftRequest;
import ua.obs.payroll.infrastructure.paymentwire.Party;
import ua.obs.payroll.infrastructure.paymentwire.Payment;
import ua.obs.payroll.infrastructure.paymentwire.PaymentData;
import ua.obs.payroll.infrastructure.paymentwire.PaymentServiceGrpc;
import ua.obs.payroll.infrastructure.paymentwire.PaymentType;
import ua.obs.payroll.infrastructure.paymentwire.ReadPayrollDraftRequest;
import ua.obs.payroll.infrastructure.paymentwire.TaxInfo;

/** The remote adapter uses mTLS machine identity, without storing corporate access tokens in outbox jobs. */
@Component
public final class GrpcPaymentGateway implements PaymentGateway {
    private final ManagedChannel channel;
    private final long deadlineMs;

    public GrpcPaymentGateway(PaymentGatewayProperties configuration) {
        deadlineMs = configuration.deadlineMs();
        boolean configured = present(configuration.address()) || present(configuration.certificate())
                || present(configuration.privateKey()) || present(configuration.ca());
        if (!configured) { channel = null; return; }
        if (!present(configuration.address()) || !present(configuration.certificate())
                || !present(configuration.privateKey()) || !present(configuration.ca()))
            throw new IllegalArgumentException("Configure payment address and all payment mTLS material together");
        try {
            SslContext tls = GrpcSslContexts.forClient().trustManager(new File(configuration.ca()))
                    .keyManager(new File(configuration.certificate()), new File(configuration.privateKey())).build();
            channel = NettyChannelBuilder.forTarget(configuration.address()).sslContext(tls)
                    .maxInboundMessageSize(131072).build();
        } catch (Exception exception) { throw new IllegalStateException("Invalid payment mTLS configuration", exception); }
    }

    @Override
    public PaymentDraftReceipt create(PaymentDraftInstruction instruction) {
        if (channel == null) throw unavailable();
        CreatePayrollDraftRequest request = request(instruction);
        try {
            Payment response = PaymentServiceGrpc.newBlockingStub(channel).withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS)
                    .createPayrollDraft(request);
            PaymentDraftReceipt receipt = receipt(response, instruction.clientId(), null);
            if (!"DRAFT".equals(receipt.state()) || receipt.revision() != 1)
                throw new PayrollProblem(502, "INVALID_PAYMENT_RESPONSE");
            return receipt;
        } catch (StatusRuntimeException exception) { throw failure(exception); }
    }

    @Override
    public PaymentDraftReceipt read(UUID clientId, UUID paymentId) {
        if (channel == null) throw unavailable();
        if (clientId == null || paymentId == null) throw new PayrollProblem(400, "INVALID_PAYMENT_REFERENCE");
        try {
            Payment response = PaymentServiceGrpc.newBlockingStub(channel).withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS)
                    .readPayrollDraft(ReadPayrollDraftRequest.newBuilder().setClientId(clientId.toString())
                            .setPaymentId(paymentId.toString()).build());
            return receipt(response, clientId, paymentId);
        } catch (StatusRuntimeException exception) { throw failure(exception); }
    }

    static CreatePayrollDraftRequest request(PaymentDraftInstruction instruction) {
        if (instruction == null || instruction.idempotencyKey() == null || instruction.clientId() == null
                || instruction.projectId() == null || instruction.runId() == null || instruction.lineId() == null
                || instruction.kind() == null || instruction.sourceAccountId() == null || instruction.documentDate() == null
                || instruction.amountMinor() < 1 || !present(instruction.recipientName())
                || !present(instruction.recipientTaxId()) || !present(instruction.recipientBankName()) || !present(instruction.purpose())
                || instruction.recipientIban() == null || !instruction.recipientIban().matches("UA[0-9]{27}"))
            throw new PayrollProblem(400, "INVALID_PAYMENT_INSTRUCTION");
        Party beneficiary = Party.newBuilder().setName(instruction.recipientName()).setTaxId(instruction.recipientTaxId())
                .setAccount(instruction.recipientIban()).setBankCode(instruction.recipientIban().substring(4, 10))
                .setBankName(instruction.recipientBankName()).setCountry("UA").setType(instruction.kind() == PayrollPaymentKind.PAYROLL_SALARY ? "F" : "U").build();
        PaymentData.Builder data = PaymentData.newBuilder().setType(PaymentType.PAYMENT_TYPE_DOMESTIC)
                .setSourceAccountId(instruction.sourceAccountId().toString()).setCurrency("UAH")
                .setAmountMinor(instruction.amountMinor()).setDocumentDate(instruction.documentDate().toString())
                .setValueDate(instruction.documentDate().toString()).setDocumentNumber(documentNumber(instruction.idempotencyKey()))
                .setPurpose(instruction.purpose()).setBeneficiary(beneficiary);
        if (instruction.kind() != PayrollPaymentKind.PAYROLL_SALARY) {
            TaxInfo.Builder tax = TaxInfo.newBuilder().setCode("101").setAmountMinor(instruction.amountMinor())
                    .setTaxType(instruction.kind().name()).setAccount(instruction.recipientIban());
            if (present(instruction.budgetCode())) tax.setBudgetCode(instruction.budgetCode());
            data.addTaxes(tax);
        }
        return CreatePayrollDraftRequest.newBuilder().setClientId(instruction.clientId().toString())
                .setIdempotencyKey(instruction.idempotencyKey().toString()).setSourceProjectId(instruction.projectId().toString())
                .setSourceRunId(instruction.runId().toString()).setSourceLineId(instruction.lineId().toString())
                .setKind(ua.obs.payroll.infrastructure.paymentwire.PayrollPaymentKind.valueOf("PAYROLL_PAYMENT_KIND_" + instruction.kind().name()))
                .setData(data).build();
    }

    private static String documentNumber(UUID idempotencyKey) { return "PR" + idempotencyKey.toString().replace("-", ""); }
    private static PaymentDraftReceipt receipt(Payment payment, UUID clientId, UUID paymentId) {
        try {
            UUID actualId = UUID.fromString(payment.getId());
            if (!actualId.toString().equals(payment.getId()) || !clientId.toString().equals(payment.getClientId())
                    || payment.getRevision() < 1 || (paymentId != null && !paymentId.equals(actualId))
                    || !payment.getState().name().startsWith("PAYMENT_STATE_")
                    || payment.getState() == ua.obs.payroll.infrastructure.paymentwire.PaymentState.PAYMENT_STATE_UNSPECIFIED)
                throw new IllegalArgumentException("Invalid payment receipt");
            return new PaymentDraftReceipt(actualId, payment.getRevision(), payment.getState().name().substring("PAYMENT_STATE_".length()));
        } catch (IllegalArgumentException exception) { throw new PayrollProblem(502, "INVALID_PAYMENT_RESPONSE"); }
    }
    private static PayrollProblem failure(StatusRuntimeException exception) {
        return switch (exception.getStatus().getCode()) {
            case INVALID_ARGUMENT -> new PayrollProblem(422, "PAYMENT_INSTRUCTION_REJECTED");
            case PERMISSION_DENIED -> new PayrollProblem(403, "PAYROLL_SOURCE_ACCOUNT_DENIED".equals(exception.getStatus().getDescription())
                    ? "PAYROLL_SOURCE_ACCOUNT_DENIED" : "PAYMENT_WORKLOAD_DENIED");
            case UNAUTHENTICATED -> new PayrollProblem(403, "PAYMENT_WORKLOAD_DENIED");
            case NOT_FOUND -> new PayrollProblem(404, "PAYMENT_NOT_FOUND");
            case FAILED_PRECONDITION -> "PAYMENT_INVALID".equals(exception.getStatus().getDescription())
                    ? new PayrollProblem(422, "PAYMENT_INSTRUCTION_REJECTED") : new PayrollProblem(409, "PAYMENT_CONFLICT");
            case ABORTED, ALREADY_EXISTS -> new PayrollProblem(409, "PAYMENT_CONFLICT");
            default -> unavailable();
        };
    }
    private static boolean present(String value) { return value != null && !value.isBlank(); }
    private static PayrollProblem unavailable() { return new PayrollProblem(503, "PAYMENT_SERVICE_UNAVAILABLE"); }
    @PreDestroy public void close() { if (channel != null) channel.shutdownNow(); }
}
