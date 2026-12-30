package org.fable.service.ai;

import org.fable.config.AppProperties;
import org.fable.model.dto.ai.AiServiceStatus;
import org.fable.model.dto.settings.AiSearchSettings;
import org.fable.model.dto.settings.AppSettings;
import org.fable.service.appsettings.AppSettingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AiSearchHealthServiceTest {

    @Mock
    private AppSettingService appSettingService;

    private AppProperties appProperties;
    private AppSettings appSettings;

    @BeforeEach
    void setUp() {
        appProperties = new AppProperties();
        appProperties.getAiSearch().setBaseUrl("http://ai-search:8080");
        appProperties.getAiSearch().setReadTimeoutMs(600_000);
        appProperties.getAiSearch().setConnectTimeoutMs(3_000);
        appProperties.getAiSearch().setEmbeddingModel("BAAI/bge-base-en-v1.5");

        AiSearchSettings searchSettings = AiSearchSettings.builder()
                .embeddingModel("BAAI/bge-base-en-v1.5")
                .build();
        appSettings = AppSettings.builder()
                .aiSearchEnabled(true)
                .aiSearchSettings(searchSettings)
                .build();
    }

    @Test
    void getStatus_cachesWithinTtlAndInvalidatesOnModelChangeOrExplicitReset() {
        when(appSettingService.getAppSettings()).thenReturn(appSettings);
        AtomicInteger probeCalls = new AtomicInteger(0);

        AiSearchHealthService service = new AiSearchHealthService(
                appProperties, appSettingService, new ObjectMapper()
        ) {
            @Override
            RestClient buildHealthRestClient() {
                probeCalls.incrementAndGet();
                // Returning null triggers UNAVAILABLE fallback cleanly without real HTTP
                return null;
            }
        };

        AiServiceStatus first = service.getStatus();
        AiServiceStatus second = service.getStatus();
        assertThat(first.getStatus()).isEqualTo("UNAVAILABLE");
        assertThat(second).isSameAs(first);
        assertThat(probeCalls.get()).isEqualTo(1);

        // Changing configured embedding model invalidates cache automatically
        appSettings.getAiSearchSettings().setEmbeddingModel("BAAI/bge-large-en-v1.5");
        service.getStatus();
        assertThat(probeCalls.get()).isEqualTo(2);

        // Explicit force refresh bypasses cache
        service.getStatus(true);
        assertThat(probeCalls.get()).isEqualTo(3);

        // Active embedding model falls back to configured setting without extra probe
        assertThat(service.getActiveEmbeddingModel()).isEqualTo("BAAI/bge-large-en-v1.5");
        assertThat(probeCalls.get()).isEqualTo(3);
    }

    @Test
    void getActiveEmbeddingModel_returnsNullWithoutProbingWhenDisabled() {
        appSettings.setAiSearchEnabled(false);
        when(appSettingService.getAppSettings()).thenReturn(appSettings);
        AtomicInteger probeCalls = new AtomicInteger(0);

        AiSearchHealthService service = new AiSearchHealthService(
                appProperties, appSettingService, new ObjectMapper()
        ) {
            @Override
            RestClient buildHealthRestClient() {
                probeCalls.incrementAndGet();
                return null;
            }
        };

        assertThat(service.getActiveEmbeddingModel()).isNull();
        assertThat(probeCalls.get()).isZero();
    }

    @Test
    void getStatus_surfacesHttpErrorResponsesInsteadOfSwallowingJsonBody() throws Exception {
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress(0), 0);
        server.createContext("/health", exchange -> {
            byte[] body = "{\"detail\":\"Unauthorized\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(401, body.length);
            try (java.io.OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        try {
            appProperties.getAiSearch().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            when(appSettingService.getAppSettings()).thenReturn(appSettings);
            AiSearchHealthService service = new AiSearchHealthService(appProperties, appSettingService, new ObjectMapper());

            AiServiceStatus status = service.getStatus(true);

            assertThat(status.getStatus()).isEqualTo("UNAVAILABLE");
            assertThat(status.isServiceReachable()).isFalse();
            assertThat(status.getError()).contains("401");
        } finally {
            server.stop(0);
        }
    }
}
