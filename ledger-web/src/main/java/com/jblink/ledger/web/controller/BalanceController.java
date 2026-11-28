package com.jblink.ledger.web.controller;

import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.QueuedAmountsService;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.web.dto.request.CreateBalanceRequest;
import com.jblink.ledger.web.dto.request.FilterRequest;
import com.jblink.ledger.web.dto.response.BalanceResponse;
import com.jblink.ledger.web.mapper.BalanceMapper;
import com.jblink.ledger.web.mapper.FilterMapper;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import java.util.List;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Balances (05 §3), a port of Blnk {@code api/balance.go}. {@code include[]=identity} and the
 * identity endpoint arrive with ticket 29.
 */
@RestController
@Validated
@RequestMapping("/balances")
public class BalanceController {

  /** 05 §13.1: balances page by 10 unless {@code limit} says otherwise. */
  static final int DEFAULT_LIMIT = 10;

  private static final String LEDGER = "ledger";

  private final BalanceService balances;
  private final QueuedAmountsService queued;

  public BalanceController(BalanceService balances, QueuedAmountsService queued) {
    this.balances = balances;
    this.queued = queued;
  }

  @ApiResponse(responseCode = "201", description = "Created")
  @PostMapping
  public ResponseEntity<BalanceResponse> create(@Valid @RequestBody CreateBalanceRequest request) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(BalanceMapper.toResponse(balances.create(BalanceMapper.toModel(request))));
  }

  /**
   * {@code include} is read both as Gin's repeated {@code include} and as {@code include[]}. Only
   * {@code with_queued=true} exactly (Blnk) adds the {@code queued_*} sums (03 §9).
   */
  @GetMapping("/{id}")
  public ResponseEntity<BalanceResponse> get(
      @PathVariable String id,
      @RequestParam(name = "include", required = false) @Nullable List<String> include,
      @RequestParam(name = "include[]", required = false) @Nullable List<String> includeArray,
      @RequestParam(name = "with_queued", required = false) @Nullable String withQueued) {
    boolean withLedger =
        Stream.concat(
                include == null ? Stream.empty() : include.stream(),
                includeArray == null ? Stream.empty() : includeArray.stream())
            .anyMatch(LEDGER::equals);
    Balance balance = balances.get(id, withLedger);
    return ResponseEntity.ok(
        BalanceMapper.toResponse(
            balance, "true".equals(withQueued) ? queued.queuedAmounts(id) : null));
  }

  @GetMapping("/indicator/{indicator}/currency/{currency}")
  public ResponseEntity<BalanceResponse> getByIndicator(
      @PathVariable String indicator, @PathVariable String currency) {
    return ResponseEntity.ok(
        BalanceMapper.toResponse(balances.getByIndicator(indicator, currency)));
  }

  @GetMapping
  public ResponseEntity<List<BalanceResponse>> list(
      @RequestParam MultiValueMap<String, String> params) {
    return ResponseEntity.ok(
        balances.list(FilterMapper.fromQuery(params, DEFAULT_LIMIT)).data().stream()
            .map(BalanceMapper::toResponse)
            .toList());
  }

  @PostMapping("/filter")
  public ResponseEntity<Object> filter(@RequestBody FilterRequest request) {
    return FilterMapper.toResponse(
        balances.list(FilterMapper.fromBody(request)), BalanceMapper::toResponse);
  }
}
