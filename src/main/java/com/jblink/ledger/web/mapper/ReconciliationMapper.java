package com.jblink.ledger.web.mapper;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.service.domain.MatchingRuleValidator;
import com.jblink.ledger.service.domain.StatementParser;
import com.jblink.ledger.service.model.InstantExternalRecord;
import com.jblink.ledger.service.model.MatchingCriterion;
import com.jblink.ledger.service.model.MatchingRule;
import com.jblink.ledger.service.model.NewMatchingRule;
import com.jblink.ledger.service.model.Reconciliation;
import com.jblink.ledger.service.model.StartReconciliation;
import com.jblink.ledger.service.model.UploadResult;
import com.jblink.ledger.web.dto.request.InstantReconciliationRequest;
import com.jblink.ledger.web.dto.request.MatchingRuleRequest;
import com.jblink.ledger.web.dto.request.StartReconciliationRequest;
import com.jblink.ledger.web.dto.response.MatchingRuleResponse;
import com.jblink.ledger.web.dto.response.ReconciliationResponse;
import com.jblink.ledger.web.dto.response.UploadResponse;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** Reconciliation DTOs to and from service models (hand-written: flat records). */
public final class ReconciliationMapper {

  private ReconciliationMapper() {}

  /**
   * The rule as the service takes it. Each {@code allowable_drift} is bounds-checked first, before
   * the service compares it with anything (05 protocol: no arithmetic on an unchecked request
   * decimal); an out-of-range one is {@code RECON_RULE_INVALID}.
   */
  public static NewMatchingRule toModel(MatchingRuleRequest request) {
    List<MatchingRuleRequest.Criterion> criteria = request.criteria();
    if (criteria != null) {
      for (MatchingRuleRequest.Criterion c : criteria) {
        BigDecimal drift = c == null ? null : c.allowableDrift();
        if (drift != null && !MatchingRuleValidator.isDriftInRange(drift)) {
          throw new ValidationException(
              ErrorCode.RECON_RULE_INVALID, MatchingRuleValidator.DRIFT_OUT_OF_RANGE);
        }
      }
    }
    return new NewMatchingRule(
        orEmpty(request.name()),
        request.description(),
        criteria == null
            ? List.of()
            : criteria.stream()
                .map(c ->
                    new MatchingCriterion(
                        orEmpty(c.field()),
                        orEmpty(c.operator()),
                        c.value(),
                        c.pattern(),
                        c.allowableDrift()))
                .toList());
  }

  public static MatchingRuleResponse toResponse(MatchingRule rule) {
    return new MatchingRuleResponse(
        rule.ruleId(),
        rule.createdAt(),
        rule.updatedAt(),
        rule.name(),
        rule.description(),
        rule.criteria().stream().map(ReconciliationMapper::toResponse).toList());
  }

  public static UploadResponse toResponse(UploadResult result) {
    return new UploadResponse(result.uploadId(), result.recordCount(), result.source());
  }

  private static MatchingRuleResponse.Criterion toResponse(MatchingCriterion c) {
    BigDecimal drift = c.allowableDrift();
    return new MatchingRuleResponse.Criterion(
        c.field(),
        c.operator(),
        orEmpty(c.value()),
        orEmpty(c.pattern()),
        drift == null ? BigDecimal.ZERO : drift);
  }

  public static ReconciliationResponse toResponse(Reconciliation r) {
    return new ReconciliationResponse(
        r.reconciliationId(),
        r.uploadId(),
        r.status(),
        r.matchedTransactions(),
        r.unmatchedTransactions(),
        r.dryRun(),
        r.startedAt(),
        r.completedAt());
  }

  public static StartReconciliation toModel(StartReconciliationRequest request) {
    return new StartReconciliation(
        request.strategy(),
        ruleIds(request.matchingRuleIds()),
        request.groupingCriteria(),
        Boolean.TRUE.equals(request.dryRun()));
  }

  public static StartReconciliation toModel(InstantReconciliationRequest request) {
    String strategy = request.strategy();
    return new StartReconciliation(
        strategy == null || strategy.isBlank() ? null : strategy,
        ruleIds(request.matchingRuleIds()),
        request.groupingCriteria(),
        Boolean.TRUE.equals(request.dryRun()));
  }

  /**
   * The inline external transactions, each checked before any arithmetic: an amount is required
   * with at most {@link StatementParser#AMOUNT_MAX_SCALE} decimal places and {@link
   * StatementParser#AMOUNT_MAX_INTEGER_DIGITS} whole digits (as in uploads), and a date is
   * required.
   *
   * @throws ValidationException {@code GEN_VALIDATION_ERROR} naming the first bad entry
   */
  public static List<InstantExternalRecord> toRecords(
      List<InstantReconciliationRequest.ExternalTransaction> externals) {
    List<InstantExternalRecord> records = new ArrayList<>(externals.size());
    for (int i = 0; i < externals.size(); i++) {
      InstantReconciliationRequest.ExternalTransaction e = externals.get(i);
      String where = "external_transactions[" + i + "]";
      if (e == null) {
        throw invalid(where + ": must be an object");
      }
      BigDecimal amount = e.amount();
      if (amount == null || !StatementParser.isAmount(amount)) {
        throw invalid(where + ": invalid amount");
      }
      Instant date = e.date();
      if (date == null) {
        throw invalid(where + ": date is required");
      }
      records.add(
          new InstantExternalRecord(
              e.id(),
              amount,
              orEmpty(e.currency()),
              orEmpty(e.reference()),
              orEmpty(e.description()),
              date,
              orEmpty(e.source())));
    }
    return records;
  }

  private static List<String> ruleIds(@Nullable List<String> ids) {
    return ids == null ? List.of() : ids.stream().filter(Objects::nonNull).toList();
  }

  private static ValidationException invalid(String message) {
    return new ValidationException(ErrorCode.GEN_VALIDATION_ERROR, message);
  }

  private static String orEmpty(@Nullable String s) {
    return s == null ? "" : s;
  }
}
