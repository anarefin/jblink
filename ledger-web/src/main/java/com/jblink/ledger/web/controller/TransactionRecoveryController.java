package com.jblink.ledger.web.controller;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.util.GoDurations;
import com.jblink.ledger.service.QueuedTransactionRecovery;
import com.jblink.ledger.service.model.RecoveryRun;
import com.jblink.ledger.web.dto.response.RecoverResponse;
import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /transactions/recover?threshold=5m} (05 §5, 04 §6; Jblink {@code
 * RecoverQueuedTransactions}): operators and client reconciliation jobs (11 §6) re-drive the
 * caller's QUEUED transactions older than {@code threshold} that have no queue copy. The threshold
 * is a Go-style duration, 2m when absent, and at least 2m. {@code transactions:write} (07 §5).
 */
@RestController
public class TransactionRecoveryController {

  static final Duration DEFAULT_THRESHOLD = Duration.ofMinutes(2);

  private final QueuedTransactionRecovery recovery;

  public TransactionRecoveryController(QueuedTransactionRecovery recovery) {
    this.recovery = recovery;
  }

  /** 200 {@code {recovered, threshold}}; {@code recovered} counts the rows settled. */
  @PostMapping("/transactions/recover")
  public ResponseEntity<RecoverResponse> recover(
      @RequestParam(name = "threshold", required = false) @Nullable String threshold) {
    Duration parsed = DEFAULT_THRESHOLD;
    if (threshold != null && !threshold.isEmpty()) {
      try {
        parsed = GoDurations.parse(threshold);
      } catch (IllegalArgumentException e) {
        throw new ValidationException(
            ErrorCode.GEN_VALIDATION_ERROR, "invalid threshold duration: " + e.getMessage());
      }
    }
    RecoveryRun run = recovery.recoverBoundTenant(parsed);
    return ResponseEntity.ok(new RecoverResponse(run.recovered(), GoDurations.format(parsed)));
  }
}
