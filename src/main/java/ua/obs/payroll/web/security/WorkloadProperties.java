package ua.obs.payroll.web.security;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("payroll.workloads")
public record WorkloadProperties(Set<String> readers, Set<String> writers, Map<String, Set<UUID>> crmClients) {
    public WorkloadProperties {
        readers = identities(readers);
        writers = identities(writers);
        Map<String, Set<UUID>> bindings = new HashMap<>();
        if (crmClients != null) {
            crmClients.forEach((workload, clients) -> {
                if (!validIdentity(workload) || clients == null || clients.isEmpty()) {
                    throw new IllegalArgumentException("CRM workloads require an exact SPIFFE identity and client bindings");
                }
                bindings.put(workload, Set.copyOf(clients));
            });
        }
        crmClients = Map.copyOf(bindings);
    }

    private static Set<String> identities(Set<String> values) {
        Set<String> result = values == null ? Set.of() : Set.copyOf(values);
        for (String value : result) {
            if (!validIdentity(value)) throw new IllegalArgumentException("Workloads require exact SPIFFE URI identities");
        }
        return result;
    }

    static boolean validIdentity(String value) {
        if (value == null || value.length() > 255) return false;
        try {
            URI uri = URI.create(value);
            return "spiffe".equals(uri.getScheme()) && uri.getHost() != null && uri.getPort() == -1
                    && uri.getUserInfo() == null && uri.getQuery() == null && uri.getFragment() == null
                    && uri.getPath() != null && uri.getPath().startsWith("/") && uri.getPath().length() > 1;
        } catch (IllegalArgumentException exception) { return false; }
    }
}
