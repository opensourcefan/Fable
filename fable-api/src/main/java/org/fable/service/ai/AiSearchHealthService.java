package org.fable.service.ai;

import lombok.RequiredArgsConstructor;
import org.fable.config.AppProperties;
import org.fable.model.dto.ai.AiServiceStatus;
import org.fable.service.appsettings.AppSettingService;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

@Service
@RequiredArgsConstructor
public class AiSearchHealthService {

    static final int HEALTH_READ_TIMEOUT_MS = 5_000;
    static final long STATUS_CACHE_TTL_MS = 15_000L;

    private record CachedStatus(String baseUrl, String configuredModel, AiServiceStatus status, long expiresAtMs) {}

    private final AppProperties appProperties;
    private final AppSettingService appSettingService;
    private final ObjectMapper objectMapper;
    private final AtomicReference<CachedStatus> statusCache = new AtomicReference<>();

    public AiServiceStatus getStatus() {
        return getStatus(false);
    }

    public AiServiceStatus getStatus(boolean forceRefresh) {
        var settings = appSettingService.getAppSettings();
        boolean enabled = settings.isAiSearchEnabled();
        String baseUrl = appProperties.getAiSearch().getBaseUrl();

        if (!enabled) {
            statusCache.set(null);
            return AiServiceStatus.builder()
                    .enabled(false)
                    .serviceReachable(false)
                    .status("DISABLED")
                    .message("AI Search is disabled in settings.")
                    .error(null)
                    .baseUrl(baseUrl)
                    .modelExists(null)
                    .modelPath(null)
                    .build();
        }

        String configuredModel = settings.getAiSearchSettings() != null
                ? settings.getAiSearchSettings().getEmbeddingModel()
                : appProperties.getAiSearch().getEmbeddingModel();
        long now = System.currentTimeMillis();

        if (!forceRefresh) {
            CachedStatus cached = statusCache.get();
            if (cached != null
                    && now < cached.expiresAtMs()
                    && Objects.equals(cached.baseUrl(), baseUrl)
                    && Objects.equals(cached.configuredModel(), configuredModel)) {
                return cached.status();
            }
        }

        AiServiceStatus computed;
        try {
            RestClient restClient = buildHealthRestClient();

            Map<String, Object> healthPayload = getForMap(restClient, baseUrl + "/health");

            computed = mapHealthPayload(baseUrl, healthPayload);
        } catch (Exception ex) {
            computed = AiServiceStatus.builder()
                    .enabled(true)
                    .serviceReachable(false)
                    .status("UNAVAILABLE")
                    .message("Could not reach AI Search service. Start the AI Search container or set AI_SEARCH_SERVICE_BASE_URL to a reachable endpoint.")
                    .error(ex.getMessage())
                    .baseUrl(baseUrl)
                    .modelExists(null)
                    .modelPath(null)
                    .embeddingModel(null)
                    .build();
        }

        statusCache.set(new CachedStatus(baseUrl, configuredModel, computed, System.currentTimeMillis() + STATUS_CACHE_TTL_MS));
        return computed;
    }

    public String getActiveEmbeddingModel() {
        var settings = appSettingService.getAppSettings();
        if (!settings.isAiSearchEnabled()) {
            return null;
        }
        AiServiceStatus status = getStatus(false);
        if (status != null && status.getEmbeddingModel() != null) {
            return status.getEmbeddingModel();
        }
        if (settings.getAiSearchSettings() != null && settings.getAiSearchSettings().getEmbeddingModel() != null) {
            return settings.getAiSearchSettings().getEmbeddingModel();
        }
        return appProperties.getAiSearch().getEmbeddingModel();
    }

    public void invalidateCache() {
        statusCache.set(null);
    }

    private AiServiceStatus mapHealthPayload(String baseUrl, Map<String, Object> healthPayload) {
        if (healthPayload == null || healthPayload.isEmpty()) {
            return AiServiceStatus.builder()
                    .enabled(true)
                    .serviceReachable(false)
                    .status("ERROR")
                    .message("AI Search service returned an empty health response.")
                    .error("Empty health response")
                    .baseUrl(baseUrl)
                    .modelExists(null)
                    .modelPath(null)
                    .embeddingModel(null)
                    .build();
        }

        String rawStatus = asNormalizedString(healthPayload.get("status"));
        boolean modelExists = asBoolean(healthPayload.get("modelExists"));
        String modelPath = asNullableString(healthPayload.get("modelPath"));
        String loadError = asNullableString(healthPayload.get("loadError"));
        String payloadEmbeddingModel = asNullableString(healthPayload.get("embeddingModel"));
        String embeddingModel = payloadEmbeddingModel != null ? payloadEmbeddingModel : appProperties.getAiSearch().getEmbeddingModel();
        Boolean llmWarmed = healthPayload.containsKey("llmWarmed") ? asBoolean(healthPayload.get("llmWarmed")) : null;

        return switch (rawStatus) {
            case "ok" -> AiServiceStatus.builder()
                    .enabled(true)
                    .serviceReachable(true)
                    .status("READY")
                    .message("AI Search service is ready.")
                    .error(null)
                    .baseUrl(baseUrl)
                    .modelExists(modelExists)
                    .modelPath(modelPath)
                    .embeddingModel(embeddingModel)
                    .llmWarmed(llmWarmed)
                    .build();
            case "warming" -> AiServiceStatus.builder()
                    .enabled(true)
                    .serviceReachable(false)
                    .status("STARTING")
                    .message(modelExists
                            ? "AI Search service is reachable and still loading the embedding model."
                            : "AI Search service is reachable and preparing the embedding model file.")
                    .error(null)
                    .baseUrl(baseUrl)
                    .modelExists(modelExists)
                    .modelPath(modelPath)
                    .embeddingModel(embeddingModel)
                    .llmWarmed(llmWarmed)
                    .build();
            case "load_failed" -> AiServiceStatus.builder()
                    .enabled(true)
                    .serviceReachable(false)
                    .status("ERROR")
                    .message("AI Search service is reachable but model initialization failed.")
                    .error(loadError != null ? loadError : "Model load failed — check container logs for details.")
                    .baseUrl(baseUrl)
                    .modelExists(modelExists)
                    .modelPath(modelPath)
                    .embeddingModel(embeddingModel)
                    .llmWarmed(llmWarmed)
                    .build();
            case "missing_model" -> AiServiceStatus.builder()
                    .enabled(true)
                    .serviceReachable(false)
                    .status("ERROR")
                    .message("AI Search service is reachable but no embedding model file is available yet.")
                    .error(modelPath == null
                            ? "Missing embedding model file"
                            : "Missing embedding model file at " + modelPath)
                    .baseUrl(baseUrl)
                    .modelExists(modelExists)
                    .modelPath(modelPath)
                    .embeddingModel(embeddingModel)
                    .llmWarmed(llmWarmed)
                    .build();
            default -> AiServiceStatus.builder()
                    .enabled(true)
                    .serviceReachable(false)
                    .status("ERROR")
                    .message("AI Search service returned an unrecognized health status.")
                    .error(rawStatus.isBlank() ? "Missing health status" : "Unrecognized status: " + rawStatus)
                    .baseUrl(baseUrl)
                    .modelExists(modelExists)
                    .modelPath(modelPath)
                    .embeddingModel(embeddingModel)
                    .llmWarmed(llmWarmed)
                    .build();
        };
    }

    private String asNormalizedString(Object value) {
        if (value == null) {
            return "";
        }
        return value.toString().trim().toLowerCase();
    }

    private boolean asBoolean(Object value) {
        if (value instanceof Boolean b) {
            return b;
        }
        if (value instanceof String s) {
            return Boolean.parseBoolean(s);
        }
        return false;
    }

    private String asNullableString(Object value) {
        if (value == null) {
            return null;
        }
        String normalized = value.toString().trim();
        return normalized.isEmpty() ? null : normalized;
    }

    public Map<String, Object> triggerReload() {
        invalidateCache();
        boolean enabled = appSettingService.getAppSettings().isAiSearchEnabled();
        if (!enabled) {
            return Map.of("triggered", false, "reason", "AI Search is disabled.");
        }
        try {
            RestClient restClient = buildHealthRestClient();
            String baseUrl = appProperties.getAiSearch().getBaseUrl();
            Map<String, Object> result = postForMap(restClient, baseUrl + "/v1/reload", null);
            invalidateCache();
            return result != null ? result : Map.of("triggered", false, "reason", "Empty response from AI Search service.");
        } catch (Exception ex) {
            return Map.of("triggered", false, "reason", "Could not reach AI Search service: " + ex.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> postForMap(RestClient restClient, String uri, Object body) {
        byte[] bytes = restClient.post()
                .uri(uri)
                .body(body != null ? body : Map.of())
                .exchange((request, response) -> readResponseOrThrow(response));
        if (bytes == null || bytes.length == 0) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(bytes, Map.class);
        } catch (Exception e) {
            throw new RuntimeException("Failed to parse AI Search response: " + e.getMessage(), e);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> getForMap(RestClient restClient, String uri) {
        byte[] bytes = restClient.get()
                .uri(uri)
                .exchange((request, response) -> readResponseOrThrow(response));
        if (bytes == null || bytes.length == 0) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(bytes, Map.class);
        } catch (Exception e) {
            throw new RuntimeException("Failed to parse AI Search response: " + e.getMessage(), e);
        }
    }

    private byte[] readResponseOrThrow(org.springframework.http.client.ClientHttpResponse response) throws java.io.IOException {
        byte[] bytes = response.getBody().readAllBytes();
        HttpStatusCode status = response.getStatusCode();
        if (status.isError()) {
            String bodyText = bytes.length > 0 ? new String(bytes, StandardCharsets.UTF_8) : "";
            throw new RestClientResponseException(
                    "AI Search service returned HTTP " + status.value() + (bodyText.isBlank() ? "" : ": " + bodyText),
                    status,
                    response.getStatusText(),
                    response.getHeaders(),
                    bytes,
                    StandardCharsets.UTF_8
            );
        }
        return bytes;
    }

    RestClient buildHealthRestClient() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(appProperties.getAiSearch().getConnectTimeoutMs());
        int configuredReadTimeout = appProperties.getAiSearch().getReadTimeoutMs();
        factory.setReadTimeout(configuredReadTimeout > 0
                ? Math.min(configuredReadTimeout, HEALTH_READ_TIMEOUT_MS)
                : HEALTH_READ_TIMEOUT_MS);

        RestClient.Builder builder = RestClient.builder().requestFactory(factory);
        String secret = appProperties.getAiSearch().getSharedSecret();
        if (secret != null && !secret.isBlank()) {
            builder.defaultHeader(AiSearchAuthHeaders.HEADER_NAME, secret);
        }
        return builder.build();
    }
}
