package org.fable.service.ai;

import lombok.RequiredArgsConstructor;
import org.fable.config.AppProperties;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

@Component
@RequiredArgsConstructor
public class AiServiceEndpointResolver {

    private static final Set<String> DOCKER_INTERNAL_HOSTS = Set.of("app-ai-panel", "fable-ai-panel", "ai-panel");
    static final long RESOLVED_CACHE_TTL_MS = 15_000L;

    public record ResolvedEndpoint(String baseUrl, Map<String, Object> healthPayload) {}

    private record CachedBaseUrl(String configuredUrl, String resolvedUrl, long expiresAtMs) {}

    private final AppProperties appProperties;
    private final AtomicReference<CachedBaseUrl> resolvedCache = new AtomicReference<>();

    public String getConfiguredBaseUrl() {
        return normalize(appProperties.getAi().getBaseUrl());
    }

    public List<String> getCandidateBaseUrls() {
        LinkedHashSet<String> candidates = new LinkedHashSet<>();
        String configured = getConfiguredBaseUrl();
        if (!configured.isBlank()) {
            candidates.add(configured);
        }

        candidates.addAll(buildLocalFallbacks(configured));
        return new ArrayList<>(candidates);
    }

    public void invalidateCache() {
        resolvedCache.set(null);
    }

    public String resolveBaseUrl(RestClient restClient) {
        String configured = getConfiguredBaseUrl();
        long now = System.currentTimeMillis();
        CachedBaseUrl cached = resolvedCache.get();
        if (cached != null
                && now < cached.expiresAtMs()
                && Objects.equals(cached.configuredUrl(), configured)) {
            return cached.resolvedUrl();
        }
        return resolveBaseUrlWithHealth(restClient).baseUrl();
    }

    @SuppressWarnings("unchecked")
    public ResolvedEndpoint resolveBaseUrlWithHealth(RestClient restClient) {
        Exception lastFailure = null;
        String configured = getConfiguredBaseUrl();

        LinkedHashSet<String> orderedCandidates = new LinkedHashSet<>();
        CachedBaseUrl cached = resolvedCache.get();
        if (cached != null && Objects.equals(cached.configuredUrl(), configured)) {
            orderedCandidates.add(cached.resolvedUrl());
        }
        orderedCandidates.addAll(getCandidateBaseUrls());

        for (String candidate : orderedCandidates) {
            try {
                Map<String, Object> payload = restClient.get()
                        .uri(candidate + "/health")
                        .retrieve()
                        .body(Map.class);
                resolvedCache.set(new CachedBaseUrl(configured, candidate, System.currentTimeMillis() + RESOLVED_CACHE_TTL_MS));
                return new ResolvedEndpoint(candidate, payload);
            } catch (Exception ex) {
                lastFailure = ex;
            }
        }

        resolvedCache.set(null);
        throw new IllegalStateException("Could not reach AI service using configured or fallback endpoints.", lastFailure);
    }

    private List<String> buildLocalFallbacks(String configured) {
        if (configured.isBlank()) {
            return List.of();
        }

        try {
            URI uri = URI.create(configured);
            String host = uri.getHost();
            if (host == null || !DOCKER_INTERNAL_HOSTS.contains(host.toLowerCase())) {
                return List.of();
            }

            String scheme = uri.getScheme() == null ? "http" : uri.getScheme();
            int port = uri.getPort();
            LinkedHashSet<String> fallbacks = new LinkedHashSet<>();

            addHostFallback(fallbacks, scheme, "localhost", port);
            addHostFallback(fallbacks, scheme, "127.0.0.1", port);

            for (Integer candidatePort : getHostMappedPorts(port)) {
                addHostFallback(fallbacks, scheme, "localhost", candidatePort);
                addHostFallback(fallbacks, scheme, "127.0.0.1", candidatePort);
            }

            return new ArrayList<>(fallbacks);
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private List<Integer> getHostMappedPorts(int configuredPort) {
        Map<String, String> envOverrides = new LinkedHashMap<>();
        envOverrides.put("AI_SERVICE_HOST_PORT", System.getenv("AI_SERVICE_HOST_PORT"));
        envOverrides.put("AI_PANEL_PORT", System.getenv("AI_PANEL_PORT"));
        envOverrides.put("BOOKLORE_AI_PORT", System.getenv("BOOKLORE_AI_PORT"));

        LinkedHashSet<Integer> ports = new LinkedHashSet<>();
        for (String value : envOverrides.values()) {
            Integer parsed = parsePort(value);
            if (parsed != null) {
                ports.add(parsed);
            }
        }

        if (configuredPort == 8080) {
            ports.add(18080);
        }

        ports.remove(configuredPort);
        return new ArrayList<>(ports);
    }

    private Integer parsePort(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }

        try {
            int parsed = Integer.parseInt(value.trim());
            return parsed > 0 ? parsed : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private void addHostFallback(Set<String> fallbacks, String scheme, String host, int port) {
        String authority = port > 0 ? host + ":" + port : host;
        fallbacks.add(scheme + "://" + authority);
    }

    private String normalize(String value) {
        if (value == null) {
            return "";
        }

        String normalized = value.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }
}