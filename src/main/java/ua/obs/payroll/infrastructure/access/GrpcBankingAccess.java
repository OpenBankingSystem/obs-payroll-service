package ua.obs.payroll.infrastructure.access;

import io.grpc.ManagedChannel;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.NettyChannelBuilder;
import io.netty.handler.ssl.SslContext;
import jakarta.annotation.PreDestroy;
import java.io.File;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;
import ua.obs.payroll.application.access.PayrollIdentity;
import ua.obs.payroll.application.access.PayrollAccess;
import ua.obs.payroll.domain.PayrollProblem;
import ua.obs.payroll.infrastructure.access.accesswire.CheckProfilePermissionRequest;
import ua.obs.payroll.infrastructure.access.accesswire.CorporateProfileAccessServiceGrpc;
import ua.obs.payroll.infrastructure.access.accesswire.ResolveProfileAccessRequest;
import ua.obs.payroll.infrastructure.access.accesswire.ResolveProfileAccessResponse;
import ua.obs.payroll.infrastructure.access.authwire.AccessContextServiceGrpc;
import ua.obs.payroll.infrastructure.access.authwire.ResolveAccessContextRequest;
import ua.obs.payroll.infrastructure.access.authwire.ResolveAccessContextResponse;

/** Resolves Auth identity and current membership/permissions through mTLS on every request. */
@Component
public final class GrpcBankingAccess implements PayrollAccess {
    private static final String CORPORATE_AUDIENCE = "obs-corporate-api";
    private ManagedChannel authChannel;
    private ManagedChannel accessChannel;

    public GrpcBankingAccess(DependencyProperties properties) {
        properties.validate();
        if (!properties.configured()) {
            return;
        }
        try {
            SslContext tls = GrpcSslContexts.forClient().trustManager(new File(properties.ca()))
                    .keyManager(new File(properties.certificate()), new File(properties.privateKey())).build();
            authChannel = channel(properties.auth(), tls, 16384);
            accessChannel = channel(properties.access(), tls, 16384);
        } catch (Exception exception) {
            close();
            throw new IllegalStateException("Invalid dependency mTLS configuration", exception);
        }
    }

    @Override
    public PayrollIdentity authenticate(String token) {
        if (token == null || token.isBlank() || token.length() > 8192
                || token.chars().anyMatch(Character::isWhitespace)) {
            throw new PayrollProblem(401, "INVALID_ACCESS_TOKEN");
        }
        if (authChannel == null) {
            throw unavailable();
        }
        try {
            ResolveAccessContextResponse response = AccessContextServiceGrpc.newBlockingStub(authChannel)
                    .withDeadlineAfter(1500, TimeUnit.MILLISECONDS).resolveAccessContext(
                            ResolveAccessContextRequest.newBuilder().setAccessToken(token)
                                    .setExpectedAudience(CORPORATE_AUDIENCE).build());
            return new PayrollIdentity(identifier(response.getUserId()), identifier(response.getSessionId()),
                    identifier(response.getProfileId()), identifier(response.getLegalEntityId()));
        } catch (StatusRuntimeException exception) {
            if (exception.getStatus().getCode() == Status.Code.UNAUTHENTICATED) {
                throw new PayrollProblem(401, "INVALID_ACCESS_TOKEN");
            }
            throw unavailable();
        } catch (IllegalArgumentException exception) {
            throw new PayrollProblem(503, "INVALID_ACCESS_CONTEXT");
        }
    }

    @Override
    public void require(PayrollIdentity identity, String action, String resourceType, String resourceId) {
        if (!allowed(identity, action, resourceType, resourceId)) {
            throw new PayrollProblem(403, "ACCESS_DENIED");
        }
    }

    @Override
    public boolean allowed(PayrollIdentity identity, String action, String resourceType, String resourceId) {
        if (identity == null) {
            throw new PayrollProblem(401, "AUTHENTICATION_REQUIRED");
        }
        if (accessChannel == null) {
            throw unavailable();
        }
        try {
            ResolveProfileAccessResponse membership = CorporateProfileAccessServiceGrpc.newBlockingStub(accessChannel)
                    .withDeadlineAfter(1500, TimeUnit.MILLISECONDS).resolveProfileAccess(
                            ResolveProfileAccessRequest.newBuilder().setUserId(identity.userId().toString())
                                    .setProfileId(identity.profileId().toString()).build());
            if (!membership.getAllowed() || !identity.userId().toString().equals(membership.getUserId())
                    || !identity.profileId().toString().equals(membership.getProfileId())
                    || !identity.clientId().toString().equals(membership.getLegalEntityId())) {
                return false;
            }
            CheckProfilePermissionRequest permission = CheckProfilePermissionRequest.newBuilder()
                    .setUserId(identity.userId().toString()).setProfileId(identity.profileId().toString())
                    .setLegalEntityId(identity.clientId().toString()).setFeatureCode("PAYROLL")
                    .setAction(action).setResourceType(resourceType).setResourceId(resourceId).build();
            return CorporateProfileAccessServiceGrpc.newBlockingStub(accessChannel)
                    .withDeadlineAfter(1500, TimeUnit.MILLISECONDS).checkProfilePermission(permission).getAllowed();
        } catch (StatusRuntimeException exception) {
            throw unavailable();
        }
    }

    private static ManagedChannel channel(String address, SslContext tls, int maxMessageSize) {
        return NettyChannelBuilder.forTarget(address).sslContext(tls).maxInboundMessageSize(maxMessageSize).build();
    }

    private static UUID identifier(String value) {
        UUID id = UUID.fromString(value);
        if (id.version() != 7 || id.variant() != 2 || !id.toString().equals(value)) {
            throw new IllegalArgumentException("Invalid Auth identifier");
        }
        return id;
    }

    private static PayrollProblem unavailable() {
        return new PayrollProblem(503, "ACCESS_SERVICE_UNAVAILABLE");
    }

    @PreDestroy
    public void close() {
        if (authChannel != null) {
            authChannel.shutdownNow();
        }
        if (accessChannel != null) {
            accessChannel.shutdownNow();
        }
    }
}
