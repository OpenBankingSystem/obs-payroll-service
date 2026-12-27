package ua.obs.payroll.infrastructure.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.NettyChannelBuilder;
import io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.StreamObserver;
import io.netty.handler.ssl.ClientAuth;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ua.obs.payroll.application.access.PayrollIdentity;
import ua.obs.payroll.domain.PayrollProblem;
import ua.obs.payroll.infrastructure.access.accesswire.CheckProfilePermissionRequest;
import ua.obs.payroll.infrastructure.access.accesswire.CheckProfilePermissionResponse;
import ua.obs.payroll.infrastructure.access.accesswire.CorporateProfileAccessServiceGrpc;
import ua.obs.payroll.infrastructure.access.accesswire.ResolveProfileAccessRequest;
import ua.obs.payroll.infrastructure.access.accesswire.ResolveProfileAccessResponse;
import ua.obs.payroll.infrastructure.access.authwire.AccessContextServiceGrpc;
import ua.obs.payroll.infrastructure.access.authwire.ResolveAccessContextRequest;
import ua.obs.payroll.infrastructure.access.authwire.ResolveAccessContextResponse;
import ua.obs.payroll.support.PayrollTlsMaterial;

/** Real mTLS sockets verify the consumer wire contracts and failure behavior. */
class GrpcBankingAccessTest {
    private static final UUID USER = UUID.fromString("01900000-0000-7000-8000-000000000001");
    private static final UUID SESSION = UUID.fromString("01900000-0000-7000-8000-000000000002");
    private static final UUID PROFILE = UUID.fromString("01900000-0000-7000-8000-000000000003");
    private static final UUID CLIENT = UUID.fromString("01900000-0000-7000-8000-000000000004");
    private static final UUID ACCOUNT = UUID.fromString("01900000-0000-7000-8000-000000000005");
    private static PayrollTlsMaterial tls;
    private final AtomicReference<ResolveAccessContextRequest> authenticationRequest = new AtomicReference<>();
    private final AtomicReference<CheckProfilePermissionRequest> permissionRequest = new AtomicReference<>();
    private final AtomicReference<ResolveAccessContextResponse> context = new AtomicReference<>();
    private final AtomicReference<ResolveProfileAccessResponse> membership = new AtomicReference<>();
    private final AtomicBoolean permission = new AtomicBoolean(true);
    private final AtomicBoolean invalidToken = new AtomicBoolean();
    private final AtomicInteger checks = new AtomicInteger();
    private Server server;
    private GrpcBankingAccess access;

    @BeforeAll
    static void certificates() throws Exception {
        tls = new PayrollTlsMaterial();
    }

    @AfterAll
    static void deleteCertificates() throws Exception {
        tls.close();
    }

    @BeforeEach
    void startDependencies() throws Exception {
        context.set(ResolveAccessContextResponse.newBuilder().setUserId(USER.toString()).setSessionId(SESSION.toString())
                .setProfileId(PROFILE.toString()).setLegalEntityId(CLIENT.toString()).build());
        membership.set(ResolveProfileAccessResponse.newBuilder().setAllowed(true).setUserId(USER.toString())
                .setProfileId(PROFILE.toString()).setLegalEntityId(CLIENT.toString()).build());
        server = NettyServerBuilder.forPort(0).sslContext(GrpcSslContexts
                .forServer(tls.server.certificate().toFile(), tls.server.key().toFile())
                .trustManager(tls.caCertificate.toFile()).clientAuth(ClientAuth.REQUIRE).build())
                .addService(new AccessContextServiceGrpc.AccessContextServiceImplBase() {
                    @Override
                    public void resolveAccessContext(ResolveAccessContextRequest request,
                                                     StreamObserver<ResolveAccessContextResponse> observer) {
                        authenticationRequest.set(request);
                        if (invalidToken.get()) {
                            observer.onError(Status.UNAUTHENTICATED.asRuntimeException());
                        } else {
                            reply(observer, context.get());
                        }
                    }
                }).addService(new CorporateProfileAccessServiceGrpc.CorporateProfileAccessServiceImplBase() {
                    @Override
                    public void resolveProfileAccess(ResolveProfileAccessRequest request,
                                                     StreamObserver<ResolveProfileAccessResponse> observer) {
                        checks.incrementAndGet();
                        reply(observer, membership.get());
                    }

                    @Override
                    public void checkProfilePermission(CheckProfilePermissionRequest request,
                                                       StreamObserver<CheckProfilePermissionResponse> observer) {
                        permissionRequest.set(request);
                        reply(observer, CheckProfilePermissionResponse.newBuilder().setAllowed(permission.get()).build());
                    }
                }).build().start();
        String address = "localhost:" + server.getPort();
        access = new GrpcBankingAccess(new DependencyProperties(address, address,
                tls.client.certificate().toString(), tls.client.key().toString(), tls.caCertificate.toString()));
    }

    @AfterEach
    void stopDependencies() throws Exception {
        access.close();
        server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
    }

    @Test
    void authenticatedIdentityAndPermissionsUseFixedAudienceAndLiveMembership() {
        PayrollIdentity identity = access.authenticate("opaque-test-token");
        assertThat(identity).isEqualTo(new PayrollIdentity(USER, SESSION, PROFILE, CLIENT));
        assertThat(authenticationRequest.get().getExpectedAudience()).isEqualTo("obs-corporate-api");
        access.require(identity, "CALCULATE", "PAYROLL", CLIENT.toString());
        CheckProfilePermissionRequest request = permissionRequest.get();
        assertThat(request.getFeatureCode()).isEqualTo("PAYROLL");
        assertThat(request.getAction()).isEqualTo("CALCULATE");
        assertThat(request.getResourceType()).isEqualTo("PAYROLL");
        assertThat(request.getResourceId()).isEqualTo(CLIENT.toString());
        membership.set(membership.get().toBuilder().setAllowed(false).build());
        assertProblem(() -> access.require(identity, "CALCULATE", "PAYROLL", CLIENT.toString()), 403, "ACCESS_DENIED");
        assertThat(checks).hasValue(2);
    }

    @Test
    void foreignEchoedMembershipAndCurrentPermissionDenialFailClosed() {
        PayrollIdentity identity = access.authenticate("token");
        permission.set(false);
        assertThat(access.allowed(identity, "READ", "PAYROLL_PROJECT", ACCOUNT.toString())).isFalse();
        permission.set(true);
        membership.set(membership.get().toBuilder().setLegalEntityId(ACCOUNT.toString()).build());
        assertThat(access.allowed(identity, "READ", "PAYROLL_PROJECT", ACCOUNT.toString())).isFalse();
    }

    @Test
    void invalidTokenBaseContextAndMalformedIdsCannotAuthenticate() {
        invalidToken.set(true);
        assertProblem(() -> access.authenticate("token"), 401, "INVALID_ACCESS_TOKEN");
        invalidToken.set(false);
        context.set(context.get().toBuilder().clearProfileId().clearLegalEntityId().build());
        assertProblem(() -> access.authenticate("token"), 503, "INVALID_ACCESS_CONTEXT");
        context.set(context.get().toBuilder().setProfileId(PROFILE.toString()).setLegalEntityId(CLIENT.toString())
                .setUserId(UUID.randomUUID().toString()).build());
        assertProblem(() -> access.authenticate("token"), 503, "INVALID_ACCESS_CONTEXT");
    }

    @Test
    void dependencyFailureCannotReuseAPreviousPositiveDecision() throws Exception {
        PayrollIdentity identity = access.authenticate("token");
        access.require(identity, "READ", "PAYROLL_PROJECT", ACCOUNT.toString());
        server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        assertProblem(() -> access.authenticate("token"), 503, "ACCESS_SERVICE_UNAVAILABLE");
        assertProblem(() -> access.require(identity, "READ", "PAYROLL_PROJECT", ACCOUNT.toString()), 503, "ACCESS_SERVICE_UNAVAILABLE");
    }

    @Test
    void dependencyServerRequiresAClientCertificate() throws Exception {
        ManagedChannel anonymous = NettyChannelBuilder.forAddress("localhost", server.getPort())
                .sslContext(GrpcSslContexts.forClient().trustManager(tls.caCertificate.toFile()).build()).build();
        try {
            assertThatThrownBy(() -> AccessContextServiceGrpc.newBlockingStub(anonymous)
                    .withDeadlineAfter(2, TimeUnit.SECONDS).resolveAccessContext(
                            ResolveAccessContextRequest.newBuilder().setAccessToken("token")
                                    .setExpectedAudience("obs-corporate-api").build()))
                    .isInstanceOf(io.grpc.StatusRuntimeException.class);
            assertThat(authenticationRequest.get()).isNull();
        } finally {
            anonymous.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void partialConfigurationIsRejectedAndUnconfiguredDependenciesStayUnavailable() {
        assertThatThrownBy(() -> new GrpcBankingAccess(new DependencyProperties("localhost:1", "", "", "", "")))
                .isInstanceOf(IllegalArgumentException.class);
        GrpcBankingAccess unconfigured = new GrpcBankingAccess(new DependencyProperties("", "", "", "", ""));
        assertProblem(() -> unconfigured.authenticate("token"), 503, "ACCESS_SERVICE_UNAVAILABLE");
        unconfigured.close();
    }

    private static <T> void reply(StreamObserver<T> observer, T response) {
        observer.onNext(response);
        observer.onCompleted();
    }

    private static void assertProblem(Runnable operation, int status, String code) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(PayrollProblem.class, problem -> {
            assertThat(problem.httpStatus()).isEqualTo(status);
            assertThat(problem.code()).isEqualTo(code);
        });
    }
}
