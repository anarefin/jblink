package com.jblink.ledger.web.controller;

import com.jblink.ledger.service.HealthService;
import com.jblink.ledger.service.model.HealthStatus;
import com.jblink.ledger.web.dto.response.HealthResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Unauthenticated liveness endpoints (API-7, Jblink {@code api/api.go}, {@code cmd/server.go}). */
@RestController
public class RootController {

  /** Jblink answers {@code c.JSON(200, "server running...")}, i.e. a JSON string literal. */
  static final String SERVER_RUNNING = "\"server running...\"";

  private final HealthService healthService;

  public RootController(HealthService healthService) {
    this.healthService = healthService;
  }

  @GetMapping("/")
  public ResponseEntity<String> root() {
    return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(SERVER_RUNNING);
  }

  @GetMapping("/health")
  public ResponseEntity<HealthResponse> health() {
    HealthStatus status = healthService.databaseHealth();
    HttpStatus code = status == HealthStatus.UP ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE;
    return ResponseEntity.status(code).body(new HealthResponse(status.name()));
  }
}
