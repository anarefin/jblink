package com.jblink.ledger.web.mapper;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.service.model.BulkInflightCode;
import com.jblink.ledger.service.model.BulkInflightItem;
import com.jblink.ledger.service.model.BulkInflightOutcome;
import com.jblink.ledger.service.model.InflightActionRequest;
import com.jblink.ledger.web.dto.request.BulkInflightCommitRequest;
import com.jblink.ledger.web.dto.request.InflightUpdateRequest;
import com.jblink.ledger.web.dto.response.BulkInflightResponse;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Maps the items of a bulk commit or void (05 §5). A commit item's amounts pass exactly the checks
 * of {@code PUT /transactions/inflight/{txID}} ({@link
 * com.jblink.ledger.web.validation.InflightUpdateValidator}: {@code Money.isBounded} first, then a
 * positive integer {@code precise_amount}, a non-negative {@code amount}); a failing item refuses
 * the whole request, naming {@code transactions[i]}, before anything is acted on.
 */
public final class BulkInflightMapper {

  static final String ID_REQUIRED = "transaction_id is required";
  public static final String ITEM_DRY_RUN =
      "dry_run applies to the whole request; set it at the top level";

  private BulkInflightMapper() {}

  /**
   * A commit item, checked as a single commit's amounts are.
   *
   * @throws ValidationException {@code TXN_VALIDATION_ERROR} without an id, {@code
   *     TXN_INVALID_AMOUNT} for a bad amount; {@code details.index} is {@code index}
   */
  public static BulkInflightItem commitItem(
      int index, BulkInflightCommitRequest.@Nullable Item item, boolean dryRun) {
    String id = item == null ? null : item.transactionId();
    if (item == null || id == null || id.isBlank()) {
      throw invalid(index, "transactions", ErrorCode.TXN_VALIDATION_ERROR, ID_REQUIRED);
    }
    if (Boolean.TRUE.equals(item.dryRun()) && !dryRun) {
      throw invalid(index, "transactions", ErrorCode.TXN_VALIDATION_ERROR, ITEM_DRY_RUN);
    }
    InflightActionRequest checked;
    try {
      checked =
          InflightMapper.toModel(
              id,
              new InflightUpdateRequest(
                  "commit", item.amount(), item.preciseAmount(), true, null, null));
    } catch (ValidationException e) {
      throw invalid(index, "transactions", e.code(), e.getMessage());
    }
    return new BulkInflightItem(id, checked.amount(), checked.preciseAmount());
  }

  /**
   * A void item.
   *
   * @throws ValidationException {@code TXN_VALIDATION_ERROR} for a missing id
   */
  public static BulkInflightItem voidItem(int index, @Nullable String id) {
    if (id == null || id.isBlank()) {
      throw invalid(index, "transaction_ids", ErrorCode.TXN_VALIDATION_ERROR, ID_REQUIRED);
    }
    return BulkInflightItem.of(id);
  }

  public static BulkInflightResponse toResponse(BulkInflightOutcome outcome) {
    return new BulkInflightResponse(
        outcome.succeeded(),
        outcome.failed(),
        outcome.results().stream()
            .map(r -> {
              BulkInflightCode code = r.code();
              return new BulkInflightResponse.Result(
                  r.transactionId(), r.status(), code == null ? null : code.name(), r.message());
            })
            .toList());
  }

  private static ValidationException invalid(
      int index, String field, ErrorCode code, String message) {
    return new ValidationException(
        code, "%s[%d]: %s".formatted(field, index, message), Map.of("index", index));
  }
}
