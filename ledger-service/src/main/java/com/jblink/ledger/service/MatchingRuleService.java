package com.jblink.ledger.service;

import com.jblink.ledger.service.model.MatchingRule;
import com.jblink.ledger.service.model.NewMatchingRule;

/**
 * Matching rules of the bound tenant (08 §5.2, 05 §11), a port of Jblink {@code reconciliation.go}
 * ({@code CreateMatchingRule}, {@code UpdateMatchingRule}, {@code DeleteMatchingRule}, {@code
 * GetMatchingRule}). Ticket 36 loads a run's rules through {@link #get}.
 */
public interface MatchingRuleService {

  /**
   * Validates and stores a rule under a new {@code rule_<uuidv7>}.
   *
   * @throws com.jblink.ledger.common.exception.ValidationException {@code RECON_RULE_INVALID}
   */
  MatchingRule create(NewMatchingRule rule);

  /**
   * Validates and replaces the rule's name, description and criteria; {@code updated_at} advances
   * and {@code created_at} is kept.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code RECON_RULE_NOT_FOUND}
   * @throws com.jblink.ledger.common.exception.ValidationException {@code RECON_RULE_INVALID}
   */
  MatchingRule update(String ruleId, NewMatchingRule rule);

  /**
   * Deletes the rule.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code RECON_RULE_NOT_FOUND}
   */
  void delete(String ruleId);

  /**
   * One rule.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code RECON_RULE_NOT_FOUND}
   */
  MatchingRule get(String ruleId);
}
