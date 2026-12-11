package com.jblink.ledger.web.controller;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.HotBalanceService;
import com.jblink.ledger.service.QueuedAmountsService;
import com.jblink.ledger.service.domain.Scopes;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.Caller;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.web.dto.request.CreateBalanceRequest;
import com.jblink.ledger.web.dto.request.FilterRequest;
import com.jblink.ledger.web.dto.request.ShardBalanceRequest;
import com.jblink.ledger.web.dto.request.UpdateBalanceIdentityRequest;
import com.jblink.ledger.web.dto.response.BalanceResponse;
import com.jblink.ledger.web.mapper.BalanceMapper;
import com.jblink.ledger.web.mapper.FilterMapper;
import com.jblink.ledger.web.validation.CreateBalanceValidator;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.util.MultiValueMap;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Balances (05 §3), a port of Jblink {@code api/balance.go}. */
@RestController
@Validated
@RequestMapping("/balances")
public class BalanceController {

  /** 05 §13.1: balances page by 10 unless {@code limit} says otherwise. */
  static final int DEFAULT_LIMIT = 10;

  private static final String LEDGER = "ledger";
  static final String IDENTITY_UPDATED = "Balance identity updated successfully";

  private final BalanceService balances;
  private final QueuedAmountsService queued;
  private final HotBalanceService hotBalances;

  public BalanceController(
      BalanceService balances, QueuedAmountsService queued, HotBalanceService hotBalances) {
    this.balances = balances;
    this.queued = queued;
    this.hotBalances = hotBalances;
  }

  @ApiResponse(responseCode = "201", description = "Created")
  @PostMapping
  public ResponseEntity<BalanceResponse> create(@Valid @RequestBody CreateBalanceRequest request) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(BalanceMapper.toResponse(balances.create(BalanceMapper.toModel(request))));
  }

  /**
   * {@code include} is read both as Gin's repeated {@code include} and as {@code include[]}. Only
   * {@code with_queued=true} exactly (Jblink) adds the {@code queued_*} sums (03 §9).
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

  /**
   * Links the balance to an identity (05 §3; Jblink {@code UpdateBalanceIdentity}). Besides {@code
   * balances:write} (the scope matrix), an API key needs {@code identities:read} for the identity
   * it links (item 15 ruling, security over parity).
   */
  @PutMapping("/{id}/identity")
  public ResponseEntity<Map<String, String>> updateIdentity(
      @PathVariable String id,
      @RequestBody UpdateBalanceIdentityRequest request,
      @AuthenticationPrincipal(errorOnInvalidType = false) @Nullable Caller caller) {
    String identityId = request.identityId();
    if (identityId == null || identityId.isBlank()) {
      throw new ValidationException(ErrorCode.GEN_VALIDATION_ERROR, "identity_id is required");
    }
    ResourceScopes.require(caller, "identities", Scopes.READ);
    balances.updateIdentity(id, identityId);
    return ResponseEntity.ok(Map.of("message", IDENTITY_UPDATED));
  }

  /**
   * Makes an existing balance hot (jledger 15, D-115.1): tenant admin only (the master key or a
   * {@code tenant_admin} token; an API key gets 403 whatever its scopes). 409 {@code
   * BAL_ALREADY_HOT} or {@code BAL_HAS_INFLIGHT}, 404 {@code BAL_NOT_FOUND}, 400 {@code
   * BAL_VALIDATION_ERROR} for a bad {@code shard_count}.
   */
  @PostMapping("/{id}/shard")
  public ResponseEntity<BalanceResponse> shard(
      @PathVariable String id,
      @RequestBody(required = false) @Nullable ShardBalanceRequest request,
      @AuthenticationPrincipal(errorOnInvalidType = false) @Nullable Caller caller) {
    ResourceScopes.requireAdmin(caller);
    BigDecimal requested = request == null ? null : request.shardCount();
    @Nullable Integer shardCount =
        requested == null
            ? Integer.valueOf(NewBalance.DEFAULT_SHARD_COUNT)
            : CreateBalanceValidator.shardCount(requested);
    if (shardCount == null) {
      throw new ValidationException(
          ErrorCode.BAL_VALIDATION_ERROR, CreateBalanceValidator.SHARD_COUNT_MESSAGE);
    }
    return ResponseEntity.ok(BalanceMapper.toResponse(hotBalances.convert(id, shardCount)));
  }
}
