package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.persistence.entity.MatchingRuleRow;
import com.jblink.ledger.persistence.repository.MatchingRuleRepository;
import com.jblink.ledger.service.MatchingRuleService;
import com.jblink.ledger.service.domain.MatchingRuleValidator;
import com.jblink.ledger.service.model.MatchingCriterion;
import com.jblink.ledger.service.model.MatchingRule;
import com.jblink.ledger.service.model.NewMatchingRule;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

/**
 * Matching rules (08 §5.2) as {@code ledger_app} under RLS. The criteria are stored as the JSONB
 * array {@code [{field, operator, value, pattern, allowable_drift}]}, drift as an exact decimal.
 */
@Service
@Transactional
public class MatchingRuleServiceImpl implements MatchingRuleService {

  static final String NOT_FOUND = "matching rule not found";

  private static final JsonMapper JSON =
      JsonMapper.builder()
          .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN)
          .build();

  private static final TypeReference<List<MatchingCriterion>> CRITERIA = new TypeReference<>() {};

  private final MatchingRuleRepository rules;
  private final IdGenerator ids;

  public MatchingRuleServiceImpl(MatchingRuleRepository rules, IdGenerator ids) {
    this.rules = rules;
    this.ids = ids;
  }

  @Override
  public MatchingRule create(NewMatchingRule rule) {
    MatchingRuleValidator.validate(rule);
    return toModel(
        rules.insert(
            ids.next("rule"),
            rule.name(),
            rule.description(),
            JSON.writeValueAsString(rule.criteria())));
  }

  @Override
  public MatchingRule update(String ruleId, NewMatchingRule rule) {
    MatchingRuleValidator.validate(rule);
    return rules
        .update(ruleId, rule.name(), rule.description(), JSON.writeValueAsString(rule.criteria()))
        .map(MatchingRuleServiceImpl::toModel)
        .orElseThrow(MatchingRuleServiceImpl::notFound);
  }

  @Override
  public void delete(String ruleId) {
    if (rules.delete(ruleId) == 0) {
      throw notFound();
    }
  }

  @Override
  @Transactional(readOnly = true)
  public MatchingRule get(String ruleId) {
    return rules
        .find(ruleId)
        .map(MatchingRuleServiceImpl::toModel)
        .orElseThrow(MatchingRuleServiceImpl::notFound);
  }

  private static NotFoundException notFound() {
    return new NotFoundException(ErrorCode.RECON_RULE_NOT_FOUND, NOT_FOUND);
  }

  private static MatchingRule toModel(MatchingRuleRow row) {
    String description = row.description();
    return new MatchingRule(
        row.ruleId(),
        row.name(),
        description == null ? "" : description,
        JSON.readValue(row.criteria(), CRITERIA),
        row.createdAt(),
        row.updatedAt());
  }
}
