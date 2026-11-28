package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.audit.AuditLog;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.persistence.entity.ExternalTransactionRow;
import com.jblink.ledger.persistence.entity.ReconciliationRow;
import com.jblink.ledger.persistence.repository.ExternalTransactionRepository;
import com.jblink.ledger.persistence.repository.ReconCandidateRepository;
import com.jblink.ledger.persistence.repository.ReconciliationRepository;
import com.jblink.ledger.service.MatchingRuleService;
import com.jblink.ledger.service.ReconciliationService;
import com.jblink.ledger.service.config.ReconciliationProperties;
import com.jblink.ledger.service.domain.SearchCollections;
import com.jblink.ledger.service.model.FilteredPage;
import com.jblink.ledger.service.model.InstantExternalRecord;
import com.jblink.ledger.service.model.MatchingRule;
import com.jblink.ledger.service.model.Reconciliation;
import com.jblink.ledger.service.model.ReconciliationStarted;
import com.jblink.ledger.service.model.StartReconciliation;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Starts and reads reconciliation runs (05 §11, 08 §5.4) as {@code ledger_app} under RLS. A run
 * stores its strategy, grouping and a snapshot of its rules, so whichever worker processes or
 * resumes it matches the same way. Audit lines carry ids and counts only.
 */
@Service
@Transactional
@EnableConfigurationProperties(ReconciliationProperties.class)
public class ReconciliationServiceImpl implements ReconciliationService {

  static final String NOT_FOUND = "Reconciliation not found";
  static final String RULES_REQUIRED = "matching_rule_ids is required";
  static final String EXTERNALS_REQUIRED = "external_transactions is required";

  private final ReconciliationRepository runs;
  private final ExternalTransactionRepository externals;
  private final MatchingRuleService rules;
  private final IdGenerator ids;
  private final ReconciliationProperties properties;
  private final ApplicationEventPublisher events;
  private final SearchIndexEvents searchIndex;

  public ReconciliationServiceImpl(
      ReconciliationRepository runs,
      ExternalTransactionRepository externals,
      MatchingRuleService rules,
      IdGenerator ids,
      ReconciliationProperties properties,
      ApplicationEventPublisher events,
      SearchIndexEvents searchIndex) {
    this.searchIndex = searchIndex;
    this.runs = runs;
    this.externals = externals;
    this.rules = rules;
    this.ids = ids;
    this.properties = properties;
    this.events = events;
  }

  @Override
  public String start(String uploadId, StartReconciliation request) {
    return record(uploadId, request, request.strategy());
  }

  @Override
  public String startInstant(List<InstantExternalRecord> records, StartReconciliation request) {
    if (records.isEmpty()) {
      throw new ValidationException(ErrorCode.RECON_EXTERNAL_TXNS_REQUIRED, EXTERNALS_REQUIRED);
    }
    if (records.size() > properties.maxInstantTransactions()) {
      throw new ValidationException(
          ErrorCode.GEN_VALIDATION_ERROR,
          "too many external_transactions; max is " + properties.maxInstantTransactions());
    }
    String strategy =
        request.strategy() == null ? properties.defaultStrategy() : request.strategy();
    // Validate the run before storing anything.
    Plan plan = plan(request, strategy);
    String uploadId = ids.next("upload");
    Map<String, List<ExternalTransactionRow>> bySource = new LinkedHashMap<>();
    Set<String> seen = new HashSet<>();
    for (InstantExternalRecord r : records) {
      String id = r.id() == null || r.id().isBlank() ? ids.next("ext") : r.id();
      if (!seen.add(id)) {
        throw new ValidationException(
            ErrorCode.GEN_VALIDATION_ERROR, "an external transaction id appears more than once");
      }
      bySource
          .computeIfAbsent(r.source(), s -> new ArrayList<>())
          .add(
              new ExternalTransactionRow(
                  id, r.amount(), r.reference(), r.currency(), r.description(), r.date()));
    }
    bySource.forEach((source, rows) -> externals.insert(uploadId, source, rows));
    return record(uploadId, plan, request.dryRun(), records.size());
  }

  @Override
  @Transactional(readOnly = true)
  public Reconciliation get(String reconciliationId) {
    return runs.find(reconciliationId)
        .map(ReconciliationServiceImpl::toModel)
        .orElseThrow(() -> new NotFoundException(ErrorCode.RECON_NOT_FOUND, NOT_FOUND));
  }

  @Override
  @Transactional(readOnly = true)
  public FilteredPage<Reconciliation> list(int limit, int offset, boolean withCount) {
    List<Reconciliation> page =
        runs.page(limit, offset).stream().map(ReconciliationServiceImpl::toModel).toList();
    return new FilteredPage<>(page, withCount ? runs.count() : null);
  }

  private record Plan(String strategy, @Nullable String grouping, String rulesJson) {}

  private String record(String uploadId, StartReconciliation request, @Nullable String strategy) {
    if (strategy == null) {
      throw new ValidationException(ErrorCode.GEN_VALIDATION_ERROR, "strategy is required");
    }
    return record(uploadId, plan(request, strategy), request.dryRun(), -1);
  }

  private Plan plan(StartReconciliation request, String strategy) {
    if (request.matchingRuleIds().isEmpty()) {
      throw new ValidationException(ErrorCode.RECON_MATCHING_RULES_REQUIRED, RULES_REQUIRED);
    }
    if (!ReconciliationProperties.STRATEGIES.contains(strategy)) {
      throw new ValidationException(
          ErrorCode.GEN_VALIDATION_ERROR, "unsupported reconciliation strategy");
    }
    String grouping = request.groupingCriteria();
    if (grouping != null && grouping.isBlank()) {
      grouping = null;
    }
    if (!strategy.equals("one_to_one")) {
      if (grouping == null) {
        throw new ValidationException(
            ErrorCode.GEN_VALIDATION_ERROR, "grouping_criteria is required for " + strategy);
      }
      boolean supported =
          strategy.equals("one_to_many")
              ? ReconCandidateRepository.internalGroupKey(grouping).isPresent()
              : ReconCandidateRepository.externalGroupKey(grouping).isPresent();
      if (!supported) {
        throw new ValidationException(
            ErrorCode.GEN_VALIDATION_ERROR, "Invalid group criteria: " + grouping);
      }
    }
    List<ReconciliationRules.Snapshot> snapshot = new ArrayList<>();
    for (String ruleId : request.matchingRuleIds()) {
      MatchingRule rule = rules.get(ruleId);
      snapshot.add(new ReconciliationRules.Snapshot(rule.ruleId(), rule.criteria()));
    }
    return new Plan(strategy, grouping, ReconciliationRules.write(snapshot));
  }

  private String record(String uploadId, Plan plan, boolean dryRun, int instantCount) {
    String reconciliationId = ids.next("recon");
    runs.insert(
        reconciliationId, uploadId, dryRun, plan.strategy(), plan.grouping(), plan.rulesJson());
    String tenant = TenantContext.require();
    // Item 18 (08 §4): the run's search document commits with it.
    searchIndex.changed(SearchCollections.RECONCILIATIONS, reconciliationId);
    events.publishEvent(new ReconciliationStarted(tenant, reconciliationId));
    AuditLog audit =
        AuditLog.event("reconciliation_started")
            .with("tenant_id", tenant)
            .with("reconciliation_id", reconciliationId)
            .with("upload_id", uploadId)
            .with("strategy", plan.strategy())
            .with("dry_run", dryRun);
    if (instantCount >= 0) {
      audit = audit.with("instant_record_count", instantCount);
    }
    audit.info();
    return reconciliationId;
  }

  static Reconciliation toModel(ReconciliationRow row) {
    return new Reconciliation(
        row.reconciliationId(),
        row.uploadId(),
        row.status(),
        row.matchedTransactions(),
        row.unmatchedTransactions(),
        row.dryRun(),
        row.startedAt(),
        row.completedAt());
  }
}
