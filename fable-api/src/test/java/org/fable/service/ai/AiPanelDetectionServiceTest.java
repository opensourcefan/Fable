package org.fable.service.ai;

import com.sun.net.httpserver.HttpServer;
import org.fable.config.AppProperties;
import org.fable.service.reader.CbxReaderService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AiPanelDetectionServiceTest {

    @Mock
    private CbxReaderService cbxReaderService;

    private AppProperties appProperties;
    private AiPanelDetectionService service;
    private HttpServer server;

    @BeforeEach
    void setUp() {
        appProperties = new AppProperties();
        appProperties.getAi().setConnectTimeoutMs(1000);
        appProperties.getAi().setReadTimeoutMs(1000);
        AiServiceEndpointResolver resolver = new AiServiceEndpointResolver(appProperties);
        service = new AiPanelDetectionService(appProperties, resolver, cbxReaderService, new ObjectMapper());
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void detectPanelFlow_doesNotSendPageNumberOnlyFallbackWhenPanelsEmpty() throws Exception {
        AtomicInteger scanCalls = new AtomicInteger(0);
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/health", exchange -> {
            byte[] body = "{\"status\":\"ok\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.createContext("/v1/panel-detection/scan", exchange -> {
            int call = scanCalls.incrementAndGet();
            String json = call == 1
                    ? "{\"pages\":[{\"pageNumber\":1,\"panels\":[]}]}"
                    : "{\"pages\":[{\"pageNumber\":2,\"panels\":[{\"x\":0.1,\"y\":0.1,\"width\":0.5,\"height\":0.5}]}]}";
            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        appProperties.getAi().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());

        when(cbxReaderService.getAvailablePages(1L, "CBX")).thenReturn(List.of(1, 2));
        doAnswer(inv -> {
            OutputStream out = inv.getArgument(3);
            out.write("fake-image-bytes".getBytes(StandardCharsets.UTF_8));
            return null;
        }).when(cbxReaderService).streamPageImage(eq(1L), eq("CBX"), anyInt(), any(OutputStream.class));

        String result = service.detectPanelFlow(1L, "CBX");

        assertThat(result).contains("\"pageCount\":2");
        assertThat(scanCalls.get()).isEqualTo(2);
    }

    @Test
    void detectPanelFlow_abortsFastAfterConsecutiveFailures() throws Exception {
        AtomicInteger scanCalls = new AtomicInteger(0);
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/health", exchange -> {
            byte[] body = "{\"status\":\"ok\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.createContext("/v1/panel-detection/scan", exchange -> {
            scanCalls.incrementAndGet();
            byte[] body = "{\"detail\":\"Service unavailable\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(503, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        appProperties.getAi().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());

        when(cbxReaderService.getAvailablePages(1L, "CBX")).thenReturn(List.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10));
        doAnswer(inv -> {
            OutputStream out = inv.getArgument(3);
            out.write("fake-image-bytes".getBytes(StandardCharsets.UTF_8));
            return null;
        }).when(cbxReaderService).streamPageImage(eq(1L), eq("CBX"), anyInt(), any(OutputStream.class));

        assertThatThrownBy(() -> service.detectPanelFlow(1L, "CBX"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("consecutive");

        assertThat(scanCalls.get()).isEqualTo(AiPanelDetectionService.MAX_CONSECUTIVE_FAILURES);
    }
}
