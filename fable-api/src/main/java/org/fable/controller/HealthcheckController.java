package org.fable.controller;

import org.fable.model.dto.HealthcheckResponse;
import org.fable.model.dto.response.SuccessResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import javax.sql.DataSource;
import java.sql.Connection;
import java.time.LocalDateTime;

@Slf4j
@RestController
@RequestMapping("/api/v1/healthcheck")
@RequiredArgsConstructor
@Tag(name = "Healthcheck", description = "Endpoints for checking the health of the application")
public class HealthcheckController {

  private static final int DB_VALIDATION_TIMEOUT_SECONDS = 2;

  private final DataSource dataSource;

  @Value("${app.version}")
  private String appVersion;

  @Operation(summary = "Get a ping response", description = "Check if the application and database are responding")
  @ApiResponse(responseCode = "200", description = "Health status returned successfully")
  @ApiResponse(responseCode = "503", description = "Application database dependency is unavailable")
  @GetMapping
  public ResponseEntity<SuccessResponse<HealthcheckResponse>> getPing() {
    boolean dbHealthy = isDatabaseHealthy();
    if (!dbHealthy) {
      HealthcheckResponse downData = HealthcheckResponse.builder()
              .status("DOWN")
              .message("Database connection check failed.")
              .version(appVersion)
              .timestamp(LocalDateTime.now())
              .build();
      return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
              .body(new SuccessResponse<>(HttpStatus.SERVICE_UNAVAILABLE.value(), "Service Unavailable", downData));
    }

    HealthcheckResponse healthData = HealthcheckResponse.builder()
            .status("UP")
            .message("Application is running smoothly.")
            .version(appVersion)
            .timestamp(LocalDateTime.now())
            .build();

    return ResponseEntity.ok(new SuccessResponse<>(200, "Pong", healthData));
  }

  private boolean isDatabaseHealthy() {
    try (Connection connection = dataSource.getConnection()) {
      return connection.isValid(DB_VALIDATION_TIMEOUT_SECONDS);
    } catch (Exception e) {
      log.warn("Healthcheck database validation failed: {}", e.getMessage());
      return false;
    }
  }
}