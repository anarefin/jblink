package com.jblink.ledger.web.mapper;

import com.jblink.ledger.service.model.MatchingCriterion;
import com.jblink.ledger.service.model.MatchingRule;
import com.jblink.ledger.service.model.NewMatchingRule;
import com.jblink.ledger.service.model.UploadResult;
import com.jblink.ledger.web.dto.request.MatchingRuleRequest;
import com.jblink.ledger.web.dto.response.MatchingRuleResponse;
import com.jblink.ledger.web.dto.response.UploadResponse;
import java.math.BigDecimal;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** Reconciliation DTOs to and from service models (hand-written: flat records). */
public final class ReconciliationMapper {

  private ReconciliationMapper() {}

  public static NewMatchingRule toModel(MatchingRuleRequest request) {
    List<MatchingRuleRequest.Criterion> criteria = request.criteria();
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

  private static String orEmpty(@Nullable String s) {
    return s == null ? "" : s;
  }
}
