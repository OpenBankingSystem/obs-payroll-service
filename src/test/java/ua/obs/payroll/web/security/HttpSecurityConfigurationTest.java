package ua.obs.payroll.web.security;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.security.cert.X509Certificate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import ua.obs.payroll.application.access.PayrollAccess;
import ua.obs.payroll.application.access.PayrollIdentity;

@ExtendWith(SpringExtension.class)
@WebAppConfiguration
@ContextConfiguration(classes = {HttpSecurityConfiguration.class, HttpSecurityConfigurationTest.TestConfiguration.class})
class HttpSecurityConfigurationTest {
    static final UUID CLIENT = UUID.fromString("01900000-0000-7000-8000-000000000001");
    static final String CRM = "spiffe://payroll.test/crm";
    static final String READER = "spiffe://payroll.test/reader";
    static final String WRITER = "spiffe://payroll.test/writer";
    static final String PUBLIC = "/api/v1/payroll/projects";
    static final String INTERNAL = "/internal/v1/clients/" + CLIENT + "/payroll/projects";
    static final String CRM_PATH = "/crm/v1/clients/" + CLIENT + "/payroll/projects";
    @Autowired WebApplicationContext context;
    @Autowired PayrollAccess access;
    MockMvc mvc;

    @BeforeEach void setup() {
        reset(access);
        when(access.authenticate("valid")).thenReturn(new PayrollIdentity(CLIENT, CLIENT, CLIENT, CLIENT));
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test void publicBearerDoesNotTrustTenantHeadersOrAuthorizeMachineRoutes() throws Exception {
        mvc.perform(get(PUBLIC).header("Authorization", "Bearer valid").header("X-Client-Id", "foreign"))
                .andExpect(status().isOk()).andExpect(content().string(CLIENT.toString()));
        mvc.perform(get(INTERNAL).header("Authorization", "Bearer valid").header("X-Workload-Identity", READER))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(CRM_PATH).header("Authorization", "Bearer valid").header("X-Forwarded-Client-Cert", CRM))
                .andExpect(status().isUnauthorized());
    }

    @Test void internalWorkloadMethodsUseSeparateReadersAndWriters() throws Exception {
        mvc.perform(cert(get(INTERNAL), READER)).andExpect(status().isOk());
        mvc.perform(cert(post(INTERNAL), READER)).andExpect(status().isForbidden());
        mvc.perform(cert(post(INTERNAL), WRITER)).andExpect(status().isOk());
        mvc.perform(cert(get(INTERNAL), CRM)).andExpect(status().isForbidden());
        verifyNoInteractions(access);
    }

    @Test void crmCertificateCannotChooseAnUnboundClient() throws Exception {
        mvc.perform(cert(post(CRM_PATH), CRM)).andExpect(status().isOk());
        mvc.perform(cert(post(CRM_PATH.replace(CLIENT.toString(), UUID.randomUUID().toString())), CRM))
                .andExpect(status().isForbidden());
        mvc.perform(cert(get(CRM_PATH), READER)).andExpect(status().isForbidden());
        verifyNoInteractions(access);
    }

    @Test void tlsAndExactlyOneSpiffeIdentityAreMandatory() throws Exception {
        mvc.perform(cert(get(INTERNAL), READER).secure(false)).andExpect(status().isUnauthorized());
        X509Certificate ambiguous = mock(X509Certificate.class);
        when(ambiguous.getSubjectAlternativeNames()).thenReturn(List.of(List.of(6, READER), List.of(6, WRITER)));
        mvc.perform(get(INTERNAL).secure(true).requestAttr("jakarta.servlet.request.X509Certificate", new X509Certificate[] {ambiguous}))
                .andExpect(status().isUnauthorized());
    }

    @Test void malformedBearerAndUnknownSensitiveRoutesFailClosed() throws Exception {
        mvc.perform(get(PUBLIC).header("Authorization", "Bearer one", "Bearer two")).andExpect(status().isUnauthorized());
        mvc.perform(get(PUBLIC).header("Authorization", "Bearer one two")).andExpect(status().isUnauthorized());
        mvc.perform(post("/bank/v1/payroll/projects")).andExpect(status().isUnauthorized());
        verifyNoInteractions(access);
    }

    @Test void cnIdentityAndEmptyCrmClientBindingsCannotBeConfigured() {
        assertThatThrownBy(() -> new WorkloadProperties(Set.of("CN=reader"), Set.of(), Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new WorkloadProperties(Set.of(), Set.of(), Map.of(CRM, Set.of())))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static MockHttpServletRequestBuilder cert(MockHttpServletRequestBuilder request, String identity) throws Exception {
        X509Certificate certificate = mock(X509Certificate.class);
        when(certificate.getSubjectAlternativeNames()).thenReturn(List.of(List.of(6, identity)));
        return request.secure(true).requestAttr("jakarta.servlet.request.X509Certificate", new X509Certificate[] {certificate});
    }
    private static MockHttpServletRequestBuilder get(String path) { return org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path).servletPath(path); }
    private static MockHttpServletRequestBuilder post(String path) { return org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path).servletPath(path); }

    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods = false)
    @EnableWebMvc @EnableWebSecurity
    static class TestConfiguration {
        @Bean PayrollAccess access() { return mock(PayrollAccess.class); }
        @Bean @Primary WorkloadProperties workloads() { return new WorkloadProperties(Set.of(READER), Set.of(WRITER), Map.of(CRM, Set.of(CLIENT))); }
        @Bean ProbeController probe() { return new ProbeController(); }
    }
    @RestController
    static class ProbeController {
        @RequestMapping("/**") String identity(@AuthenticationPrincipal Object principal) {
            if (principal instanceof PayrollIdentity identity) return identity.clientId().toString();
            if (principal instanceof WorkloadIdentity identity) return identity.workload();
            return "health";
        }
    }
}
