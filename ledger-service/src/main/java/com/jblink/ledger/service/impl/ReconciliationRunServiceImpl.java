package com.jblink.ledger.service.impl;

import com.jblink.ledger.persistence.config.AdminDatabase;
import com.jblink.ledger.persistence.entity.ReconGroupRow;
import com.jblink.ledger.persistence.entity.ReconMatchRow;
import com.jblink.ledger.persistence.entity.ReconTransactionRow;
import com.jblink.ledger.persistence.entity.ReconciliationRow;
import com.jblink.ledger.persistence.repository.ReconCandidateRepository;
import com.jblink.ledger.persistence.repository.ReconCandidateRepository.GroupKey;
import com.jblink.ledger.persistence.repository.ReconCandidateRepository.Keyed;
import com.jblink.ledger.persistence.repository.ReconciliationAdminRepository;
import com.jblink.ledger.persistence.repository.ReconciliationRepository;
import com.jblink.ledger.service.MetadataService;
import com.jblink.ledger.service.ReconciliationRunService;
import com.jblink.ledger.service.config.ReconciliationProperties;
import com.jblink.ledger.service.domain.MatchingBounds;
import com.jblink.ledger.service.domain.ReconItem;
import com.jblink.ledger.service.domain.ReconciliationMatcher;
import com.jblink.ledger.service.domain.SearchCollections;
import com.jblink.ledger.service.model.MatchingCriterion;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * One step of a reconciliation run at a time (08 §5.3-5.4), a port of Jblink {@code
 * reconciliation.go} {@code processReconciliation}, {@code oneToOneReconciliation}, {@code
 * oneToManyReconciliation}, {@code manyToOneReconciliation} and {@code
 * updateMatchedTransactionsMetadata}, as {@code ledger_app} under RLS.
 *
 * <p>A step locks the run row ({@code UPDATE … status = 'in_progress'}), processes up to {@code
 * progress-interval} external units after the checkpoint, writes each unit's matches or misses
 * before the next unit is looked at (so the candidate queries never offer an internal transaction
 * already matched in the run), stamps matched internal transactions through {@link MetadataService}
 * unless the run is a dry run, and moves the checkpoint, all in one transaction.
 *
 * <ul>
 *   <li>{@code one_to_one}: per external transaction, the first {@code APPLIED} candidate within
 *       the bounds (oldest first) that the rules match; one match row with the external amount and
 *       date.
 *   <li>{@code one_to_many}: per external transaction, the first group of internal transactions
 *       (key order) whose sum, earliest date and currency the rules match; a match row per member,
 *       with the member's amount and date.
 *   <li>{@code many_to_one}: per group of external transactions (key order), the first internal
 *       candidate that matches the group; a match row per external member, with its amount and
 *       date. A miss records every member.
 * </ul>
 *
 * Unlike Jblink, a dry run also records its matches and misses (they drive the counts and keep a
 * resumed run from matching twice); only the metadata stamp is skipped.
 */
@Service
@Transactional
public class ReconciliationRunServiceImpl implements ReconciliationRunService {

  static final int CANDIDATE_PAGE = 200;

  private final ReconciliationRepository runs;
  private final ReconCandidateRepository candidates;
  private final ReconciliationAdminRepository admin;
  private final MetadataService metadata;
  private final ReconciliationProperties properties;
  private final Clock clock;
  private final SearchIndexEvents searchIndex;

  public ReconciliationRunServiceImpl(
      ReconciliationRepository runs,
      ReconCandidateRepository candidates,
      ReconciliationAdminRepository admin,
      MetadataService metadata,
      ReconciliationProperties properties,
      Clock clock,
      SearchIndexEvents searchIndex) {
    this.searchIndex = searchIndex;
    this.runs = runs;
    this.candidates = candidates;
    this.admin = admin;
    this.metadata = metadata;
    this.properties = properties;
    this.clock = clock;
  }

  @Override
  @Transactional(value = AdminDatabase.TRANSACTION_MANAGER, readOnly = true)
  public List<OpenRun> openRuns(int limit) {
    return admin.open(limit).stream()
        .map(r -> new OpenRun(r.tenantId(), r.reconciliationId()))
        .toList();
  }

  @Override
  public boolean begin(String reconciliationId) {
    boolean begun = runs.markInProgress(reconciliationId).isPresent();
    if (begun) {
      indexed(reconciliationId);
    }
    return begun;
  }

  @Override
  public void complete(String reconciliationId) {
    if (runs.complete(reconciliationId) > 0) {
      indexed(reconciliationId);
    }
  }

  @Override
  public void fail(String reconciliationId) {
    if (runs.fail(reconciliationId) > 0) {
      indexed(reconciliationId);
    }
  }

  /** Item 18 (08 §4): the run's search document follows its status and counts. */
  private void indexed(String reconciliationId) {
    searchIndex.changed(SearchCollections.RECONCILIATIONS, reconciliationId);
  }

  @Override
  public boolean processNext(String reconciliationId) {
    Optional<ReconciliationRow> locked = runs.markInProgress(reconciliationId);
    if (locked.isEmpty()) {
      return false;
    }
    ReconciliationRow run = locked.get();
    String rulesJson = run.matchingRules();
    String strategy = run.strategy();
    if (rulesJson == null || strategy == null) {
      throw new IllegalStateException("reconciliation has no stored plan");
    }
    Step step = new Step(run, ReconciliationRules.read(rulesJson));
    ReconciliationRepository.Progress progress = runs.progress(reconciliationId);
    int limit = properties.progressInterval();
    int units;
    String cursor;
    switch (strategy) {
      case "one_to_one", "one_to_many" -> {
        List<ReconTransactionRow> batch =
            candidates.externalsAfter(run.uploadId(), progress.lastProcessed(), limit);
        GroupKey key = strategy.equals("one_to_many") ? internalKey(run) : null;
        for (ReconTransactionRow ext : batch) {
          if (key == null) {
            step.oneToOne(ext);
          } else {
            step.oneToMany(ext, key);
          }
        }
        units = batch.size();
        cursor = units == 0 ? null : batch.getLast().id();
      }
      case "many_to_one" -> {
        GroupKey key = externalKey(run);
        List<String> keys =
            candidates.externalGroupKeysAfter(run.uploadId(), key, progress.lastProcessed(), limit);
        Map<String, List<ReconTransactionRow>> groups = new LinkedHashMap<>();
        keys.forEach(k -> groups.put(k, new ArrayList<>()));
        for (Keyed member : candidates.externalsInGroups(run.uploadId(), key, keys)) {
          List<ReconTransactionRow> group = groups.get(member.key());
          if (group != null) {
            group.add(member.transaction());
          }
        }
        groups.values().stream().filter(g -> !g.isEmpty()).forEach(step::manyToOne);
        units = keys.size();
        cursor = units == 0 ? null : keys.getLast();
      }
      default -> throw new IllegalStateException("unsupported reconciliation strategy");
    }
    if (cursor != null) {
      runs.saveProgress(reconciliationId, progress.processedCount() + units, cursor);
    }
    return units == limit;
  }

  private static GroupKey internalKey(ReconciliationRow run) {
    return ReconCandidateRepository.internalGroupKey(grouping(run))
        .orElseThrow(() -> new IllegalStateException("unsupported grouping criteria"));
  }

  private static GroupKey externalKey(ReconciliationRow run) {
    return ReconCandidateRepository.externalGroupKey(grouping(run))
        .orElseThrow(() -> new IllegalStateException("unsupported grouping criteria"));
  }

  private static String grouping(ReconciliationRow run) {
    String grouping = run.groupingCriteria();
    if (grouping == null) {
      throw new IllegalStateException("reconciliation has no grouping criteria");
    }
    return grouping;
  }

  /**
   * The work of one step of one run; only ever used inside {@link #processNext}'s transaction (the
   * annotation records that for the 07 §2 rule; this class is not a proxied bean).
   */
  @Transactional(propagation = Propagation.MANDATORY)
  private final class Step {

    private final ReconciliationRow run;
    private final List<List<MatchingCriterion>> rules;

    Step(ReconciliationRow run, List<List<MatchingCriterion>> rules) {
      this.run = run;
      this.rules = rules;
    }

    void oneToOne(ReconTransactionRow ext) {
      ReconItem external = item(ext);
      ReconTransactionRow match = firstCandidate(external);
      if (match == null) {
        miss(List.of(ext));
      } else {
        record(List.of(new ReconMatchRow(ext.id(), match.id(), ext.amount(), ext.date())));
      }
    }

    void oneToMany(ReconTransactionRow ext, GroupKey key) {
      ReconItem external = item(ext);
      ReconCandidateRepository.Bounds bounds = bounds(external);
      for (long offset = 0; ; offset += CANDIDATE_PAGE) {
        List<ReconGroupRow> page =
            candidates.internalGroups(run.reconciliationId(), key, bounds, CANDIDATE_PAGE, offset);
        for (ReconGroupRow g : page) {
          ReconItem group =
              new ReconItem(
                  g.ids(), g.amount(), g.date(), g.currency(), g.descriptions(), g.references());
          if (ReconciliationMatcher.matches(external, group, rules)) {
            List<ReconMatchRow> rows = new ArrayList<>();
            for (ReconTransactionRow member : candidates.internals(g.ids())) {
              rows.add(new ReconMatchRow(ext.id(), member.id(), member.amount(), member.date()));
            }
            record(rows);
            return;
          }
        }
        if (page.size() < CANDIDATE_PAGE) {
          miss(List.of(ext));
          return;
        }
      }
    }

    void manyToOne(List<ReconTransactionRow> members) {
      ReconItem group =
          ReconItem.group(members.stream().map(ReconciliationRunServiceImpl::item).toList());
      ReconTransactionRow match = firstCandidate(group);
      if (match == null) {
        miss(members);
      } else {
        record(
            members.stream()
                .map(m -> new ReconMatchRow(m.id(), match.id(), m.amount(), m.date()))
                .toList());
      }
    }

    private @Nullable ReconTransactionRow firstCandidate(ReconItem external) {
      ReconCandidateRepository.Bounds bounds = bounds(external);
      for (long offset = 0; ; offset += CANDIDATE_PAGE) {
        List<ReconTransactionRow> page =
            candidates.internalCandidates(run.reconciliationId(), bounds, CANDIDATE_PAGE, offset);
        for (ReconTransactionRow in : page) {
          if (ReconciliationMatcher.matches(external, item(in), rules)) {
            return in;
          }
        }
        if (page.size() < CANDIDATE_PAGE) {
          return null;
        }
      }
    }

    private ReconCandidateRepository.Bounds bounds(ReconItem external) {
      MatchingBounds b = MatchingBounds.of(external, rules);
      return new ReconCandidateRepository.Bounds(
          b.minAmount(), b.maxAmount(), b.minDate(), b.maxDate(), b.currency());
    }

    private void miss(List<ReconTransactionRow> externals) {
      runs.insertUnmatched(
          run.reconciliationId(),
          externals.stream()
              .map(e -> new ReconciliationRepository.Unmatched(e.id(), e.date()))
              .toList());
    }

    private void record(List<ReconMatchRow> matches) {
      runs.insertMatches(run.reconciliationId(), matches);
      if (run.dryRun()) {
        return;
      }
      String reconciledAt = Instant.now(clock).truncatedTo(ChronoUnit.SECONDS).toString();
      for (ReconMatchRow m : matches) {
        Map<String, Object> stamp = new LinkedHashMap<>();
        stamp.put("reconciled", true);
        stamp.put("reconciliation_id", run.reconciliationId());
        stamp.put("reconciled_at", reconciledAt);
        stamp.put("external_txn_id", m.externalTransactionId());
        stamp.put("reconciliation_amount", m.amount());
        metadata.update(m.internalTransactionId(), stamp);
      }
    }
  }

  private static ReconItem item(ReconTransactionRow row) {
    return ReconItem.single(
        row.id(), row.amount(), row.date(), row.currency(), row.description(), row.reference());
  }
}
