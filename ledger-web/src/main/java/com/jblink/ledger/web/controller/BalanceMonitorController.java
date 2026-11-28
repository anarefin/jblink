package com.jblink.ledger.web.controller;

import com.jblink.ledger.service.BalanceMonitorService;
import com.jblink.ledger.web.dto.request.CreateBalanceMonitorRequest;
import com.jblink.ledger.web.dto.response.BalanceMonitorResponse;
import com.jblink.ledger.web.mapper.BalanceMonitorMapper;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** Balance monitors (05 §4, ticket 28), a port of Jblink {@code api/balance.go:195-376}. */
@RestController
@Validated
@RequestMapping("/balance-monitors")
public class BalanceMonitorController {

  static final String UPDATED = "BalanceMonitor updated successfully";
  static final String PRECISION_UNCHANGED =
      ". precision was left unchanged because value was not sent with it.";
  static final String DELETED = "BalanceMonitor deleted successfully";

  private final BalanceMonitorService monitors;

  public BalanceMonitorController(BalanceMonitorService monitors) {
    this.monitors = monitors;
  }

  @ApiResponse(responseCode = "201", description = "Created")
  @PostMapping
  public ResponseEntity<BalanceMonitorResponse> create(
      @Valid @RequestBody CreateBalanceMonitorRequest request) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(
            BalanceMonitorMapper.toResponse(
                monitors.create(BalanceMonitorMapper.toModel(request))));
  }

  @GetMapping("/{id}")
  public ResponseEntity<BalanceMonitorResponse> get(@PathVariable String id) {
    return ResponseEntity.ok(BalanceMonitorMapper.toResponse(monitors.get(id)));
  }

  @GetMapping
  public ResponseEntity<List<BalanceMonitorResponse>> list() {
    return ResponseEntity.ok(
        monitors.list().stream().map(BalanceMonitorMapper::toResponse).toList());
  }

  @GetMapping("/balances/{balanceId}")
  public ResponseEntity<List<BalanceMonitorResponse>> listByBalance(
      @PathVariable String balanceId) {
    return ResponseEntity.ok(
        monitors.listByBalance(balanceId).stream().map(BalanceMonitorMapper::toResponse).toList());
  }

  /** A partial update; {@code precision_unchanged} as Jblink sends it. */
  @PutMapping("/{id}")
  public ResponseEntity<Map<String, Object>> update(
      @PathVariable String id, @RequestBody JsonNode body) {
    boolean precisionUnchanged = monitors.update(id, BalanceMonitorMapper.toPatch(body));
    Map<String, Object> response = new LinkedHashMap<>();
    response.put("message", precisionUnchanged ? UPDATED + PRECISION_UNCHANGED : UPDATED);
    if (precisionUnchanged) {
      response.put("precision_unchanged", true);
    }
    return ResponseEntity.ok(response);
  }

  @DeleteMapping("/{id}")
  public ResponseEntity<Map<String, Object>> delete(@PathVariable String id) {
    monitors.delete(id);
    return ResponseEntity.ok(Map.of("message", DELETED));
  }
}
