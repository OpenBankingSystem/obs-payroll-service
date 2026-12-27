package ua.obs.payroll.web.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.util.Base64;
import java.util.UUID;
import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ua.obs.payroll.application.access.PayrollIdentity;
import ua.obs.payroll.application.access.PayrollAccess;
import ua.obs.payroll.support.PayrollTlsMaterial;

/** Real HTTPS listener checks CA trust, servlet certificate delivery and optional client auth. */
@org.springframework.test.context.TestPropertySource(properties="obs.audit.relay-enabled=false")
@SpringBootTest(classes = HttpsWorkloadSecurityTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.config.name=payroll-https-transport-test",
        "server.ssl.enabled=true",
        "server.ssl.bundle=payroll-test",
        "server.ssl.client-auth=WANT",
        "server.forward-headers-strategy=none",
        "payroll.workloads.readers=spiffe://payroll.test/payroll-service",
        "payroll.workloads.writers=spiffe://payroll.test/writer"
})
class HttpsWorkloadSecurityTest {
    private static final PayrollTlsMaterial TLS;
    private static final PayrollTlsMaterial FOREIGN_TLS;
    private static final PayrollTlsMaterial.Leaf WRITER;
    private static final PayrollTlsMaterial.Leaf RESOLVER;
    private static final PayrollTlsMaterial.Leaf AMBIGUOUS;
    static {
        try {
            TLS = new PayrollTlsMaterial();
            FOREIGN_TLS = new PayrollTlsMaterial();
            WRITER = TLS.leaf("writer", "spiffe://payroll.test/writer");
            RESOLVER = TLS.leaf("resolver", "spiffe://payroll.test/resolver");
            AMBIGUOUS = TLS.leaf("ambiguous", "spiffe://payroll.test/payroll-service", "spiffe://payroll.test/writer");
        } catch (Exception exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }
    @LocalServerPort private int port;

    @DynamicPropertySource
    static void certificates(DynamicPropertyRegistry properties) {
        properties.add("payroll.workloads.crm-clients[spiffe://payroll.test/resolver][0]", () -> "01900000-0000-7000-8000-000000000001");
        properties.add("spring.ssl.bundle.pem.payroll-test.keystore.certificate", () -> TLS.server.certificate().toString());
        properties.add("spring.ssl.bundle.pem.payroll-test.keystore.private-key", () -> TLS.server.key().toString());
        properties.add("spring.ssl.bundle.pem.payroll-test.truststore.certificate", () -> TLS.caCertificate.toString());
    }

    @AfterAll
    static void deleteCertificates() throws Exception {
        TLS.close();
        FOREIGN_TLS.close();
    }

    @Test
    void publicBearerWorksWithoutClientCertificateAndDoesNotAuthorizeMachineRoutes() throws Exception {
        try (HttpClient browser = client(TLS, null)) {
            assertThat(send(browser, "GET", "/api/v1/payroll/projects", "valid").statusCode()).isEqualTo(200);
            assertThat(send(browser, "GET", "/internal/v1/clients/01900000-0000-7000-8000-000000000001/payroll/projects", "valid").statusCode()).isEqualTo(401);
        }
    }

    @Test
    void trustedClientCertificateSuppliesOnlyItsAllowlistedWorkloadRole() throws Exception {
        try (HttpClient reader = client(TLS, TLS.client); HttpClient writer = client(TLS, WRITER);
             HttpClient resolver = client(TLS, RESOLVER)) {
            HttpResponse<String> result = send(reader, "GET", "/internal/v1/clients/01900000-0000-7000-8000-000000000001/payroll/projects", null);
            assertThat(result.statusCode()).isEqualTo(200);
            assertThat(result.body()).isEqualTo("spiffe://payroll.test/payroll-service");
            assertThat(send(reader, "POST", "/internal/v1/clients/01900000-0000-7000-8000-000000000001/payroll/projects", null).statusCode()).isEqualTo(403);
            assertThat(send(writer, "POST", "/internal/v1/clients/01900000-0000-7000-8000-000000000001/payroll/projects", null).statusCode()).isEqualTo(200);
            assertThat(send(writer, "POST", "/crm/v1/clients/01900000-0000-7000-8000-000000000001/payroll/projects", null).statusCode()).isEqualTo(403);
            assertThat(send(resolver, "POST", "/crm/v1/clients/01900000-0000-7000-8000-000000000001/payroll/projects", null).statusCode()).isEqualTo(200);
            assertThat(send(resolver, "POST", "/crm/v1/clients/01900000-0000-7000-8000-000000000002/payroll/projects", null).statusCode()).isEqualTo(403);
        }
    }

    @Test
    void ambiguousWorkloadSanCannotBeChosenByTheCaller() throws Exception {
        try (HttpClient ambiguous = client(TLS, AMBIGUOUS)) {
            assertThat(send(ambiguous, "GET", "/internal/v1/clients/01900000-0000-7000-8000-000000000001/payroll/projects", null).statusCode()).isEqualTo(401);
        }
    }

    @Test
    void serverVerificationCannotBeDisabledAndForeignCertificateCannotImpersonateReader() throws Exception {
        try (HttpClient foreignTrust = client(FOREIGN_TLS, null)) {
            assertThatThrownBy(() -> send(foreignTrust, "GET", "/api/v1/payroll/projects", "valid"))
                    .isInstanceOf(javax.net.ssl.SSLHandshakeException.class);
        }
        try (HttpClient foreignIdentity = client(TLS, FOREIGN_TLS.client)) {
            // TLS may omit a certificate whose issuer the server did not request; it still cannot establish a workload.
            try {
                assertThat(send(foreignIdentity, "GET", "/internal/v1/clients/01900000-0000-7000-8000-000000000001/payroll/projects", null).statusCode()).isEqualTo(401);
            } catch (javax.net.ssl.SSLException exception) {
                assertThat(exception.getMessage()).isNotBlank();
            }
        }
    }

    private HttpResponse<String> send(HttpClient client, String method, String path, String token) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("https://localhost:" + port + path))
                .timeout(Duration.ofSeconds(5)).method(method, HttpRequest.BodyPublishers.noBody());
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpClient client(PayrollTlsMaterial trust, PayrollTlsMaterial.Leaf identity) throws Exception {
        CertificateFactory factory = CertificateFactory.getInstance("X.509");
        KeyStore trustStore = KeyStore.getInstance(KeyStore.getDefaultType());
        trustStore.load(null, null);
        try (InputStream input = Files.newInputStream(trust.caCertificate)) {
            trustStore.setCertificateEntry("ca", factory.generateCertificate(input));
        }
        TrustManagerFactory trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManagers.init(trustStore);
        KeyManager[] keys = null;
        if (identity != null) {
            KeyStore keyStore = KeyStore.getInstance(KeyStore.getDefaultType());
            keyStore.load(null, null);
            Certificate certificate;
            try (InputStream input = Files.newInputStream(identity.certificate())) {
                certificate = factory.generateCertificate(input);
            }
            String encoded = Files.readString(identity.key()).replace("-----BEGIN PRIVATE KEY-----", "")
                    .replace("-----END PRIVATE KEY-----", "").replaceAll("\\s", "");
            PrivateKey key = KeyFactory.getInstance("RSA")
                    .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(encoded)));
            char[] password = "test-only".toCharArray();
            keyStore.setKeyEntry("client", key, password, new Certificate[] {certificate});
            KeyManagerFactory managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            managers.init(keyStore, password);
            keys = managers.getKeyManagers();
        }
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(keys, trustManagers.getTrustManagers(), new SecureRandom());
        return HttpClient.newBuilder().sslContext(context).connectTimeout(Duration.ofSeconds(3)).build();
    }

    @Configuration(proxyBeanMethods = false)
    @TestComponent
    @EnableAutoConfiguration(excludeName = {
            "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
            "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration",
            "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration",
            "org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration"
    })
    @Import({HttpSecurityConfiguration.class, ProbeController.class})
    static class TestApplication {
        @Bean
        PayrollAccess access() {
            PayrollAccess result = mock(PayrollAccess.class);
            UUID id = UUID.fromString("01900000-0000-7000-8000-000000000001");
            when(result.authenticate("valid")).thenReturn(new PayrollIdentity(id, id, id, id));
            return result;
        }
    }

    @RestController
    @TestComponent
    static class ProbeController {
        @RequestMapping("/**")
        String identity(@AuthenticationPrincipal Object principal) {
            return principal instanceof WorkloadIdentity workload ? workload.workload() : "authenticated";
        }
    }
}
