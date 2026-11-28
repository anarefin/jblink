package com.jblink.ledger.web.controller;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ErrorEnvelope;
import com.jblink.ledger.common.exception.RateLimitedException;
import com.jblink.ledger.service.BulkTransactionService;
import com.jblink.ledger.service.DryRunService;
import com.jblink.ledger.service.config.BulkProperties;
import com.jblink.ledger.service.model.BulkResult;
import com.jblink.ledger.service.model.NewBulkTransaction;
import com.jblink.ledger.service.model.NewSplitTransaction;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.web.dto.request.BulkTransactionRequest;
import com.jblink.ledger.web.dto.request.RecordTransactionRequest;
import com.jblink.ledger.web.dto.response.BulkAcceptedResponse;
import com.jblink.ledger.web.dto.response.BulkPreviewResponse;
import com.jblink.ledger.web.dto.response.BulkTransactionResponse;
import com.jblink.ledger.web.mapper.BulkInflightMapper;
import com.jblink.ledger.web.mapper.PreviewMapper;
import com.jblink.ledger.web.mapper.TransactionMapper;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.hibernate.validator.engine.HibernateConstraintViolation;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /transactions/bulk} (05 §5, 03 §11), a port of Jblink {@code CreateBulkTransactions}
 * ({@code api/transactions.go:577}). The batch size is checked first (BK-1), then every item by the
 * {@code POST /transactions} rules, each failure naming {@code transactions[i]}; nothing is written
 * until every item passed; with {@code dry_run} the batch is then previewed (03 §10). Scope: {@code
 * transactions:write} (07 §5).
 */
@RestController
@RequestMapping("/transactions")
public class BulkTransactionController {

  static final String STARTED = "Bulk transaction processing started";

  private final BulkTransactionService bulk;
  private final DryRunService dryRuns;
  private final Validator validator;
  private final int maxItems;
  private final BulkProperties properties;

  public BulkTransactionController(
      BulkTransactionService bulk,
      DryRunService dryRuns,
      Validator validator,
      BulkProperties properties) {
    this.bulk = bulk;
    this.dryRuns = dryRuns;
    this.validator = validator;
    this.maxItems = properties.maxItems();
    this.properties = properties;
  }

  /**
   * 201 {@code {batch_id, status, transaction_count}}; with {@code run_async} 202 {@code {message,
   * batch_id, status: "processing"}}; a failed batch answers the failing item's code with {@code
   * {error, batch_id, error_detail}}.
   */
  @ApiResponse(
      responseCode = "201",
      description = "Batch recorded",
      content = @Content(schema = @Schema(implementation = BulkTransactionResponse.class)))
  @ApiResponse(
      responseCode = "202",
      description = "run_async: processing",
      content = @Content(schema = @Schema(implementation = BulkAcceptedResponse.class)))
  @ApiResponse(
      responseCode = "200",
      description = "dry_run preview",
      content = @Content(schema = @Schema(implementation = BulkPreviewResponse.class)))
  @PostMapping("/bulk")
  public ResponseEntity<?> submit(@RequestBody BulkTransactionRequest request) {
    List<@Nullable RecordTransactionRequest> items =
        request.transactions() == null ? List.of() : request.transactions();
    if (items.isEmpty()) {
      return error(ErrorCode.TXN_BULK_EMPTY, "transactions cannot be empty", null);
    }
    if (items.size() > maxItems) {
      return error(
          ErrorCode.TXN_BULK_LIMIT_EXCEEDED, "too many transactions; max is " + maxItems, null);
    }
    // Counted from the request as sent, before any item is validated or mapped: each split entry
    // is one leg, so one request cannot fan out past ledger.bulk.max-legs.
    long legs = 0;
    for (RecordTransactionRequest item : items) {
      legs += item == null ? 1 : Math.max(1, size(item.sources()) + size(item.destinations()));
    }
    if (legs > properties.maxLegs()) {
      return error(ErrorCode.TXN_BULK_LIMIT_EXCEEDED, properties.tooManyLegs(), null);
    }
    List<NewTransaction> transactions = new ArrayList<>(items.size());
    Map<Integer, NewSplitTransaction> splits = new HashMap<>();
    for (int i = 0; i < items.size(); i++) {
      RecordTransactionRequest item = items.get(i);
      ResponseEntity<?> invalid = validate(i, item, Boolean.TRUE.equals(request.dryRun()));
      if (invalid != null) {
        return invalid;
      }
      RecordTransactionRequest valid = Objects.requireNonNull(item);
      if (TransactionMapper.isSplit(valid)) {
        // Jblink QueueTransaction: recorded as one item per leg (03 §11 as built).
        NewSplitTransaction split = TransactionMapper.toSplitModel(valid);
        splits.put(i, split);
        transactions.add(split.transaction());
      } else {
        transactions.add(TransactionMapper.toModel(valid));
      }
    }
    NewBulkTransaction batch =
        new NewBulkTransaction(
            transactions,
            Boolean.TRUE.equals(request.inflight()),
            Boolean.TRUE.equals(request.atomic()),
            Boolean.TRUE.equals(request.runAsync()),
            Boolean.TRUE.equals(request.skipQueue()),
            splits);
    if (Boolean.TRUE.equals(request.dryRun())) {
      // 03 §10: validated like a real batch above, then projected; nothing is written.
      return ResponseEntity.ok(PreviewMapper.toResponse(dryRuns.bulk(batch)));
    }
    BulkResult result;
    try {
      result = bulk.submit(batch);
    } catch (RateLimitedException e) {
      return ResponseEntity.status(e.code().status())
          .header(HttpHeaders.RETRY_AFTER, "1")
          .body(ErrorEnvelope.of(e));
    }
    BulkResult.Failure failure = result.failure();
    if (failure != null) {
      Map<String, Object> body = new LinkedHashMap<>();
      body.put("error", failure.message());
      body.put("batch_id", result.batchId());
      body.put(
          "error_detail",
          ErrorEnvelope.standard(
                  failure.code(), failure.message(), Map.of("batch_id", result.batchId()))
              .get("error_detail"));
      return ResponseEntity.status(failure.code().status()).body(body);
    }
    if (BulkResult.PROCESSING.equals(result.status())) {
      return ResponseEntity.status(HttpStatus.ACCEPTED)
          .body(new BulkAcceptedResponse(STARTED, result.batchId(), result.status()));
    }
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(
            new BulkTransactionResponse(
                result.batchId(), result.status(), result.transactionCount()));
  }

  /** Jblink: {@code transactions[i]: <reason>} under the legacy {@code errors} key. */
  private @Nullable ResponseEntity<?> validate(
      int index, @Nullable RecordTransactionRequest item, boolean dryRun) {
    String prefix = "transactions[" + index + "]";
    if (item == null) {
      return invalid(index, ErrorCode.TXN_VALIDATION_ERROR, Map.of(prefix, "is required"));
    }
    Set<ConstraintViolation<RecordTransactionRequest>> violations = validator.validate(item);
    if (!violations.isEmpty()) {
      ErrorCode code = ErrorCode.TXN_VALIDATION_ERROR;
      Map<String, String> errors = new TreeMap<>();
      for (ConstraintViolation<RecordTransactionRequest> v : violations) {
        ErrorCode chosen = payloadCode(v);
        if (chosen != null) {
          code = chosen;
        }
        String path = v.getPropertyPath().toString();
        errors.merge(
            path.isEmpty() ? prefix : prefix + "." + snakeCase(path),
            v.getMessage(),
            (a, b) -> a + ", " + b);
      }
      return invalid(index, code, errors);
    }
    if (Boolean.TRUE.equals(item.dryRun()) && !dryRun) {
      // Never ignored: an item's dry_run on a real batch would otherwise be written for real.
      return invalid(
          index,
          ErrorCode.TXN_VALIDATION_ERROR,
          Map.of(prefix + ".dry_run", BulkInflightMapper.ITEM_DRY_RUN));
    }
    return null;
  }

  private static ResponseEntity<?> invalid(int index, ErrorCode code, Map<String, String> errors) {
    List<String> parts =
        errors.entrySet().stream().map(e -> e.getKey() + ": " + e.getValue()).toList();
    String message = String.join("; ", parts) + ".";
    return ResponseEntity.status(code.status())
        .body(ErrorEnvelope.legacyErrors(code, message, errors, Map.of("index", index)));
  }

  private static ResponseEntity<?> error(ErrorCode code, String message, @Nullable Object details) {
    return ResponseEntity.status(code.status())
        .body(ErrorEnvelope.standard(code, message, details));
  }

  private static @Nullable ErrorCode payloadCode(ConstraintViolation<?> violation) {
    try {
      HibernateConstraintViolation<?> hibernate =
          violation.unwrap(HibernateConstraintViolation.class);
      return hibernate.getDynamicPayload(ErrorCode.class);
    } catch (RuntimeException notHibernate) {
      return null;
    }
  }

  private static int size(@Nullable List<?> list) {
    return list == null ? 0 : list.size();
  }

  private static String snakeCase(String name) {
    return name.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(Locale.ROOT);
  }
}
