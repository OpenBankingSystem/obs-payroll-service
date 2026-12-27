package ua.obs.payroll.web.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.security.cert.X509Certificate;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;
import ua.obs.payroll.application.access.PayrollIdentity;
import ua.obs.payroll.application.access.PayrollAccess;
import ua.obs.payroll.domain.PayrollProblem;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(WorkloadProperties.class)
public class HttpSecurityConfiguration {
    @Bean
    SecurityFilterChain payrollHttpChain(HttpSecurity http, PayrollAccess access, WorkloadProperties workloads) throws Exception {
        return http.csrf(csrf -> csrf.disable()).cors(cors -> cors.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable()).formLogin(form -> form.disable())
                .httpBasic(basic -> basic.disable()).logout(logout -> logout.disable())
                .headers(Customizer.withDefaults())
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(request -> PayrollRoutePolicy.role(request.getMethod(), request.getServletPath())
                                == PayrollRoutePolicy.Role.HEALTH).permitAll()
                        .requestMatchers(request -> PayrollRoutePolicy.role(request.getMethod(), request.getServletPath())
                                != PayrollRoutePolicy.Role.DENIED).authenticated()
                        .anyRequest().denyAll())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, exception) -> error(response, 401, "AUTHENTICATION_REQUIRED"))
                        .accessDeniedHandler((request, response, exception) -> error(response, 403, "ACCESS_DENIED")))
                .addFilterBefore(new PayrollAuthenticationFilter(access, workloads), AnonymousAuthenticationFilter.class).build();
    }

    private static void error(HttpServletResponse response, int status, String code) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setHeader("Cache-Control", "no-store");
        if (status == 401) {
            response.setHeader("WWW-Authenticate", "Bearer");
        }
        response.getWriter().write("{\"code\":\"" + code + "\"}");
    }

    static String peerIdentity(HttpServletRequest request) {
        if (!request.isSecure() || !(request.getAttribute("jakarta.servlet.request.X509Certificate")
                instanceof X509Certificate[] chain) || chain.length == 0) {
            return null;
        }
        try {
            X509Certificate certificate = chain[0];
            certificate.checkValidity();
            Collection<List<?>> sans = certificate.getSubjectAlternativeNames();
            if (sans == null) {
                return null;
            }
            Set<String> identities = new HashSet<>();
            for (List<?> san : sans) {
                if (san.size() == 2 && Integer.valueOf(6).equals(san.getFirst())
                        && san.get(1) instanceof String uri && WorkloadProperties.validIdentity(uri)) {
                    identities.add(uri);
                }
            }
            return identities.size() == 1 ? identities.iterator().next() : null;
        } catch (Exception exception) {
            return null;
        }
    }

    private static final class PayrollAuthenticationFilter extends OncePerRequestFilter {
        private final PayrollAccess access;
        private final WorkloadProperties workloads;

        private PayrollAuthenticationFilter(PayrollAccess access, WorkloadProperties workloads) {
            this.access = access;
            this.workloads = workloads;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            PayrollRoutePolicy.Role role = PayrollRoutePolicy.role(request.getMethod(), request.getServletPath());
            if (role == PayrollRoutePolicy.Role.HEALTH || role == PayrollRoutePolicy.Role.DENIED) {
                chain.doFilter(request, response);
                return;
            }
            response.setHeader("Cache-Control", "no-store");
            Object principal;
            if (role == PayrollRoutePolicy.Role.CUSTOMER) {
                List<String> headers = Collections.list(request.getHeaders("Authorization"));
                if (headers.size() != 1 || !headers.getFirst().startsWith("Bearer ")) {
                    error(response, 401, "AUTHENTICATION_REQUIRED");
                    return;
                }
                String token = headers.getFirst().substring(7);
                if (token.isBlank() || token.length() > 8192 || token.chars().anyMatch(Character::isWhitespace)) {
                    error(response, 401, "INVALID_ACCESS_TOKEN");
                    return;
                }
                try {
                    PayrollIdentity identity = access.authenticate(token);
                    if (identity == null) {
                        throw new PayrollProblem(503, "INVALID_ACCESS_CONTEXT");
                    }
                    principal = identity;
                } catch (PayrollProblem problem) {
                    error(response, problem.httpStatus(), problem.code());
                    return;
                }
            } else {
                String workload = peerIdentity(request);
                if (workload == null) {
                    error(response, 401, "WORKLOAD_AUTHENTICATION_REQUIRED");
                    return;
                }
                request.setAttribute(ua.obs.payroll.audit.AuditHttpFailureFilter.CONTEXT,ua.obs.payroll.audit.AuditContext.workload(workload));
                Set<String> permitted = switch (role) {
                    case READER -> workloads.readers();
                    case WRITER -> workloads.writers();
                    case CRM -> workloads.crmClients().keySet();
                    default -> Set.of();
                };
                if (!permitted.contains(workload)) {
                    error(response, 403, "WORKLOAD_ACCESS_DENIED");
                    return;
                }
                if (role == PayrollRoutePolicy.Role.CRM) {
                    UUID clientId;
                    try {
                        String segment = request.getServletPath().split("/")[4];
                        clientId = UUID.fromString(segment);
                        if (!clientId.toString().equals(segment)) throw new IllegalArgumentException("Noncanonical client");
                    } catch (IllegalArgumentException exception) {
                        error(response, 400, "INVALID_CLIENT_ID");
                        return;
                    }
                    if (!workloads.crmClients().getOrDefault(workload, Set.of()).contains(clientId)) {
                        error(response, 403, "CRM_CLIENT_ACCESS_DENIED");
                        return;
                    }
                }
                principal = new WorkloadIdentity(workload);
            }
            SecurityContext context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of()));
            SecurityContextHolder.setContext(context);
            ua.obs.payroll.audit.AuditHttpFailureFilter.capture(request,principal);
            try {
                chain.doFilter(request, response);
            } finally {
                SecurityContextHolder.clearContext();
            }
        }
    }
}
