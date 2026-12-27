package ua.obs.payroll.infrastructure.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.grpc.Grpc;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.Metadata;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.StreamObserver;
import io.netty.handler.ssl.ClientAuth;
import java.security.cert.X509Certificate;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ua.obs.payroll.application.payment.PaymentDraftInstruction;
import ua.obs.payroll.application.payment.PaymentDraftReceipt;
import ua.obs.payroll.application.payment.PayrollPaymentKind;
import ua.obs.payroll.domain.PayrollProblem;
import ua.obs.payroll.infrastructure.paymentwire.CreatePayrollDraftRequest;
import ua.obs.payroll.infrastructure.paymentwire.Payment;
import ua.obs.payroll.infrastructure.paymentwire.PaymentServiceGrpc;
import ua.obs.payroll.infrastructure.paymentwire.PaymentState;
import ua.obs.payroll.infrastructure.paymentwire.PaymentType;
import ua.obs.payroll.infrastructure.paymentwire.ReadPayrollDraftRequest;

/** Real mTLS and generated consumer contract; remote bank dispatch is deliberately absent. */
class GrpcPaymentGatewayIntegrationTest {
    private static final String IDENTITY = "spiffe://obs.test/payroll";
    private static final UUID CLIENT = UUID.fromString("01991df1-1000-7000-8000-000000000003");
    private static final UUID PAYMENT = UUID.fromString("01991df1-1000-7000-8000-000000000010");
    private static PaymentTlsFixture tls;
    private static PaymentTlsFixture.Leaf certificate;
    private static Server server;
    private static CreatePayrollDraftRequest received;
    private static ReadPayrollDraftRequest read;
    private static Status failure;
    private static boolean invalidResponse;
    private final ArrayList<GrpcPaymentGateway> gateways = new ArrayList<>();

    @BeforeAll static void start() throws Exception {
        tls = new PaymentTlsFixture();
        PaymentTlsFixture.Leaf serverCertificate = tls.leaf("server", "spiffe://obs.test/payment");
        certificate = tls.leaf("payroll", IDENTITY);
        server = NettyServerBuilder.forPort(0)
                .sslContext(GrpcSslContexts.forServer(serverCertificate.certificate().toFile(), serverCertificate.key().toFile())
                        .trustManager(tls.authority.toFile()).clientAuth(ClientAuth.REQUIRE).build())
                .intercept(new ServerInterceptor() {
                    @Override public <Q, A> ServerCall.Listener<Q> interceptCall(ServerCall<Q, A> call,
                            Metadata metadata, ServerCallHandler<Q, A> next) {
                        try {
                            X509Certificate peer = (X509Certificate) call.getAttributes().get(Grpc.TRANSPORT_ATTR_SSL_SESSION).getPeerCertificates()[0];
                            assertThat(peer.getSubjectAlternativeNames()).anySatisfy(entry -> {
                                assertThat(entry.get(0)).isEqualTo(6); assertThat(entry.get(1)).isEqualTo(IDENTITY);
                            });
                            return next.startCall(call, metadata);
                        } catch (Exception exception) { throw new IllegalStateException(exception); }
                    }
                }).addService(new PaymentServiceGrpc.PaymentServiceImplBase() {
                    @Override public void createPayrollDraft(CreatePayrollDraftRequest request, StreamObserver<Payment> observer) {
                        received = request; respond(observer, 1);
                    }
                    @Override public void readPayrollDraft(ReadPayrollDraftRequest request, StreamObserver<Payment> observer) {
                        read = request; respond(observer, 7);
                    }
                }).build().start();
    }
    @AfterAll static void stop() throws Exception { server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS); tls.close(); }
    @BeforeEach void reset() { received = null; read = null; failure = null; invalidResponse = false; }
    @org.junit.jupiter.api.AfterEach void cleanup() { gateways.forEach(GrpcPaymentGateway::close); }

    @Test void sendsSalaryDraftWithStableReferencesAndReadsExternalRevision() {
        GrpcPaymentGateway gateway = gateway();
        PaymentDraftInstruction instruction = instruction(PayrollPaymentKind.PAYROLL_SALARY);
        assertThat(gateway.create(instruction)).isEqualTo(new PaymentDraftReceipt(PAYMENT, 1, "DRAFT"));
        assertThat(received.getIdempotencyKey()).isEqualTo(instruction.idempotencyKey().toString());
        assertThat(received.getSourceRunId()).isEqualTo(instruction.runId().toString());
        assertThat(received.getSourceLineId()).isEqualTo(instruction.lineId().toString());
        assertThat(received.getData().getType()).isEqualTo(PaymentType.PAYMENT_TYPE_DOMESTIC);
        assertThat(received.getData().getCurrency()).isEqualTo("UAH");
        assertThat(received.getData().getAmountMinor()).isEqualTo(770000L);
        assertThat(received.getData().getBeneficiary().getBankName()).isEqualTo("Банк отримувача");
        assertThat(received.getData().getBeneficiary().getBankCode()).isEqualTo("322313");
        assertThat(received.getData().getDocumentNumber()).hasSize(34);
        assertThat(received.getData().getTaxesList()).isEmpty();
        assertThat(gateway.read(CLIENT, PAYMENT).revision()).isEqualTo(7);
        assertThat(read.getClientId()).isEqualTo(CLIENT.toString());
        assertThat(read.getPaymentId()).isEqualTo(PAYMENT.toString());
    }

    @Test void allThreeTaxKindsCarryStructuredTaxFields() {
        GrpcPaymentGateway gateway = gateway();
        for (PayrollPaymentKind kind : new PayrollPaymentKind[] {PayrollPaymentKind.PAYROLL_PIT,
                PayrollPaymentKind.PAYROLL_MILITARY, PayrollPaymentKind.PAYROLL_ESV}) {
            gateway.create(instruction(kind));
            assertThat(received.getKind().name()).isEqualTo("PAYROLL_PAYMENT_KIND_" + kind.name());
            assertThat(received.getData().getTaxesCount()).isEqualTo(1);
            assertThat(received.getData().getTaxes(0).getCode()).isEqualTo("101");
            assertThat(received.getData().getTaxes(0).getBudgetCode()).isEqualTo("11010100");
            assertThat(received.getData().getTaxes(0).getAmountMinor()).isEqualTo(770000L);
            assertThat(received.getData().getBeneficiary().getType()).isEqualTo("U");
        }
    }

    @Test void esvContributionAccountDoesNotRequireABudgetCode() {
        PaymentDraftInstruction base = instruction(PayrollPaymentKind.PAYROLL_ESV);
        PaymentDraftInstruction contribution = new PaymentDraftInstruction(base.idempotencyKey(), base.clientId(), base.projectId(),
                base.runId(), base.lineId(), base.kind(), base.sourceAccountId(), base.recipientName(), base.recipientTaxId(),
                base.recipientIban(), base.recipientBankName(), base.amountMinor(), base.documentDate(), base.purpose(), null);
        gateway().create(contribution);
        assertThat(received.getData().getTaxes(0).hasBudgetCode()).isFalse();
        assertThat(received.getData().getTaxes(0).getCode()).isEqualTo("101");
    }

    @Test void failsClosedForUnconfiguredDependenciesRejectedWorkloadsAndInvalidResponses() {
        GrpcPaymentGateway disabled = new GrpcPaymentGateway(new PaymentGatewayProperties(null, null, null, null, null));
        assertThatThrownBy(() -> disabled.create(instruction(PayrollPaymentKind.PAYROLL_SALARY)))
                .isInstanceOfSatisfying(PayrollProblem.class, problem -> assertThat(problem.httpStatus()).isEqualTo(503));
        GrpcPaymentGateway gateway = gateway();
        failure = Status.PERMISSION_DENIED;
        assertThatThrownBy(() -> gateway.create(instruction(PayrollPaymentKind.PAYROLL_SALARY)))
                .isInstanceOfSatisfying(PayrollProblem.class, problem -> assertThat(problem.code()).isEqualTo("PAYMENT_WORKLOAD_DENIED"));
        failure = null; invalidResponse = true;
        assertThatThrownBy(() -> gateway.read(CLIENT, PAYMENT))
                .isInstanceOfSatisfying(PayrollProblem.class, problem -> assertThat(problem.code()).isEqualTo("INVALID_PAYMENT_RESPONSE"));
    }

    @Test void doesNotAcceptPartialTlsConfiguration() {
        assertThatThrownBy(() -> new GrpcPaymentGateway(new PaymentGatewayProperties("localhost:1", null, null, null, null)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private GrpcPaymentGateway gateway() {
        GrpcPaymentGateway gateway = new GrpcPaymentGateway(new PaymentGatewayProperties("localhost:" + server.getPort(),
                certificate.certificate().toString(), certificate.key().toString(), tls.authority.toString(), 5000L));
        gateways.add(gateway); return gateway;
    }
    private static void respond(StreamObserver<Payment> observer, long revision) {
        if (failure != null) { observer.onError(failure.asRuntimeException()); return; }
        observer.onNext(Payment.newBuilder().setId(PAYMENT.toString()).setClientId(invalidResponse ? UUID.randomUUID().toString() : CLIENT.toString())
                .setRevision(revision).setState(PaymentState.PAYMENT_STATE_DRAFT).build()); observer.onCompleted();
    }
    private static PaymentDraftInstruction instruction(PayrollPaymentKind kind) {
        return new PaymentDraftInstruction(UUID.randomUUID(), CLIENT, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                kind, UUID.randomUUID(), "Отримувач", "1234567890", "UA713223130000026000999010090", "Банк отримувача",
                770000L, LocalDate.of(2026, 10, 10), "Зарплата за жовтень 2026", "11010100");
    }
}
