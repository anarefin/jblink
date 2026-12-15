package com.jblink.ledger.web.controller;

import com.jblink.ledger.common.filter.FilterRequests;
import com.jblink.ledger.service.TransactionQueryService;
import com.jblink.ledger.web.dto.request.FilterRequest;
import com.jblink.ledger.web.dto.response.TransactionResponse;
import com.jblink.ledger.web.mapper.FilterMapper;
import com.jblink.ledger.web.mapper.TransactionMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
 * Transaction reads (05 §5, §13; 11 §6), a port of Jblink {@code api/transactions.go} ({@code
 * GetTransaction}, {@code GetTransactionByRef}, {@code GetAllTransactions}, {@code
 * FilterTransactions}). Every route is {@code transactions:read}, the filter POST included (07 §5).
 */
@RestController
@Validated
@RequestMapping("/transactions")
public class TransactionQueryController {

  /** 05 §13.1: transactions page by 20. */
  static final int DEFAULT_LIMIT = 20;

  private final TransactionQueryService transactions;

  public TransactionQueryController(TransactionQueryService transactions) {
    this.transactions = transactions;
  }

  @GetMapping("/{id}")
  public ResponseEntity<TransactionResponse> get(@PathVariable String id) {
    return ResponseEntity.ok(TransactionMapper.toResponse(transactions.get(id)));
  }

  @GetMapping("/reference/{reference}")
  public ResponseEntity<TransactionResponse> getByReference(@PathVariable String reference) {
    return ResponseEntity.ok(TransactionMapper.toResponse(transactions.getByReference(reference)));
  }

  /**
   * As in Jblink, a bad {@code limit} is coerced rather than refused: not a positive integer means
   * 20, above 100 means 100, and a bad or negative {@code offset} means 0.
   */
  @GetMapping
  public ResponseEntity<List<TransactionResponse>> list(
      @RequestParam MultiValueMap<String, String> params) {
    Map<String, List<String>> coerced = new LinkedHashMap<>(params);
    int limit = intOr(params.getFirst("limit"), DEFAULT_LIMIT);
    coerced.put(
        "limit",
        List.of(
            String.valueOf(
                limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, FilterRequests.MAX_LIMIT))));
    coerced.put(
        "offset", List.of(String.valueOf(Math.max(intOr(params.getFirst("offset"), 0), 0))));
    return ResponseEntity.ok(
        transactions.list(FilterMapper.fromQuery(coerced, DEFAULT_LIMIT)).data().stream()
            .map(TransactionMapper::toResponse)
            .toList());
  }

  @PostMapping("/filter")
  public ResponseEntity<Object> filter(@RequestBody FilterRequest request) {
    return FilterMapper.toResponse(
        transactions.list(FilterMapper.fromBody(request)), TransactionMapper::toResponse);
  }

  private static int intOr(@org.jspecify.annotations.Nullable String raw, int fallback) {
    if (raw == null) {
      return fallback;
    }
    try {
      return Integer.parseInt(raw.trim());
    } catch (NumberFormatException e) {
      return fallback;
    }
  }
}
